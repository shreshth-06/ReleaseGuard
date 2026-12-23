#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
unset OPENAI_API_KEY LLM_PROVIDER
out=${1:-$(mktemp -d)}; mkdir -p "$out"; out=$(cd "$out" && pwd); chmod 777 "$out"
rm -f "${out:?}"/evidence-*
private=$(mktemp -d)
P=releaseguard; W=$P-browser-worker-1; K=$P-kafka-1
shop() { infra/compose.sh --profile demo up -d --no-build --wait buggyshop >/dev/null 2>&1; }
healthy() { for i in {1..60}; do [[ $(docker inspect -f '{{.State.Health.Status}}' "$1") == healthy ]] && return; sleep 1; done; echo "FAIL  $1 is not healthy again"; status=1; }
configured=${BUGGYSHOP_DEFECTS:-}
N=rg-runs-check; . infra/tests/temporary-stack.sh
finish() {
  rm -rf "${private:?}"
  docker start $K $P-s3-gateway-1 $W >/dev/null; healthy $K; healthy $W
  clean
  BUGGYSHOP_DEFECTS=$configured shop || echo "Start the shop again: infra/compose.sh --profile demo up -d buggyshop"
}
trap finish EXIT
status=0
verify() { if [[ $1 == "$2" ]]; then echo "PASS  $3"; else echo "FAIL  $3: $1"; status=1; fi; }
sql() { docker exec $PG psql -U "$POSTGRES_USER" -d $DB -Atc "$1"; }
part() {
  docker run --rm -i --ipc=host --user pwuser --network $N -e ADMIN_EMAIL -e ADMIN_PASSWORD -e BASE=http://$N-ui:8080 -e PART="$1" \
    -v "$PWD/apps/buggyshop/node_modules:/work/node_modules:ro" -v "$PWD/frontend/releaseguard-ui/node_modules/axe-core/axe.min.js:/work/axe.js:ro" \
    -v "$PWD/frontend/releaseguard-ui/e2e:/work/e2e:ro" -v "$out:/out" -w /work mcr.microsoft.com/playwright:v1.66.1-noble node e2e/runs.mjs || status=1
}
kafka() { docker exec -i -e KAFKA_HEAP_OPTS=-Xmx128m $K "/opt/kafka/bin/$1" --bootstrap-server localhost:9092 "${@:2}" 2>/dev/null || true; }
consume() { kafka kafka-console-consumer.sh --topic "$1" --from-beginning --timeout-ms 7000 "${@:2}"; }

echo "== A shop with BUG-04"
(export BUGGYSHOP_DEFECTS=BUG-04; shop)
part main
echo "== The same shop, repaired"
(export BUGGYSHOP_DEFECTS=; shop)
part healthy

echo "== Keys"
verify "$(docker inspect -f '{{range .Mounts}}{{.Name}} {{end}}' $W | grep -c signing-private || true)" 0 "The Worker has no private key"
verify "$(docker exec $P-core-service-1 ls -ln /signing | grep -c -- '^-r-------- .* 10001 .*core-signing-key.pem')" 1 "Core's private key can be read by Core's user alone"
verify "$(docker exec $W printenv | grep -cE 'S3_CORE|POSTGRES|REDIS|OPENAI' || true)" 0 "The Worker has no other service's secrets"

echo "== Forged, changed and repeated requests"
run=$(sql "SELECT id FROM test_runs ORDER BY queued_at LIMIT 1")
consume rg.execution.run.requested.v1 | grep -aF "$run" | head -1 > "$private/request.json"
before=$(sql "SELECT count(*) FROM test_case_attempts")
RUN=$run IN=$private/request.json python3 - > "$private/forged.txt" <<'P'
import json, os, uuid
line = open(os.environ['IN']).read().strip()
def new(change):
    e = json.loads(line); key = str(uuid.uuid4()); e['payload']['executionId'] = key
    change(e['payload']); return f'{key}|{json.dumps(e, ensure_ascii=False)}'
print(new(lambda p: None))
print(new(lambda p: p.update(retryCount=2)))
print(new(lambda p: p['testCases'][0]['plan']['steps'][0].update(relativePath='/cart')))
print(new(lambda p: p['environment'].update(baseUrl='http://kafka:9092')))
print(new(lambda p: p['testCases'][0]['approval'].update(approvedBy=str(uuid.uuid4()))))
print(new(lambda p: p.pop('signature')))
print(os.environ['RUN'] + '|' + line)
P
mark=$(date -u +%Y-%m-%dT%H:%M:%SZ)
kafka kafka-console-producer.sh --topic rg.execution.run.requested.v1 --reader-property parse.key=true --reader-property 'key.separator=|' < "$private/forged.txt" >/dev/null
sleep 4
consume rg.dlq.execution.run.requested.v1 --formatter-property print.key=true --formatter-property print.headers=true > "$private/dead.txt"
count() { local n=0 key; while IFS='|' read -r key _; do if [[ $key != "$run" ]] && grep -aF "$key" "$private/dead.txt" | grep -aqF "rg-error-code:$1"; then n=$((n + 1)); fi; done < "$private/forged.txt"; echo $n; }
verify "$(count SIGNATURE_INVALID)" 5 "Five changed requests are refused for their signature"
verify "$(count CONTRACT_VIOLATION)" 1 "A request without a signature is refused"
verify "$(docker logs --since "$mark" $W 2>&1 | grep -c "Run $run skipped: already seen" || true)" 1 "The genuine request does not run a second time"
verify "$(docker logs --since "$mark" $W 2>&1 | grep -cE 'Run .* started' || true)" 0 "No browser started for any of them"
verify "$(sql "SELECT count(*) FROM test_case_attempts")" "$before" "No result was added"

echo "== The test account"
for t in requested progressed completed; do consume rg.execution.run.$t.v1; done > "$private/events.txt"
consume rg.execution.test.completed.v1 >> "$private/events.txt"
docker exec $PG pg_dump -U "$POSTGRES_USER" $DB > "$private/database.sql"
docker logs $W > "$private/worker.log" 2>&1; docker logs $N-core > "$private/core.log" 2>&1
QA_P=$RG_QA_PASSWORD QA_E=$RG_QA_EMAIL OUT=$out PRIVATE=$private python3 - <<'P' || status=1
import base64, glob, io, os, urllib.parse, zipfile
secrets = [os.environ['QA_P'], os.environ['QA_E']]
forms = {f.lower().encode() for s in secrets for f in (s, urllib.parse.quote(s, safe=''), base64.b64encode(s.encode()).decode().rstrip('=')[:-1])}
def parts(path):
    data = open(path, 'rb').read(); yield path, data
    if data[:2] == b'PK':
        for n in (z := zipfile.ZipFile(io.BytesIO(data))).namelist(): yield f'{path}:{n}', z.read(n)
ok = True
for name, folder in (('the stored evidence', os.environ['OUT'] + '/evidence-*'), ('Kafka, the database and both logs', os.environ['PRIVATE'] + '/*')):
    everything = [p for path in glob.glob(folder) for p in parts(path)]
    hits = [n for n, d in everything if any(f in d.lower() for f in forms)]
    size = sum(len(d) for _, d in everything)
    good = not hits and size > 10_000
    ok &= good
    print(f"{'PASS' if good else 'FAIL'}  The test account is not in {name} ({len(everything)} parts, {size // 1024} KB){'' if good else ': ' + str(hits[:5])}")
raise SystemExit(not ok)
P

echo "== Core is killed in the middle of a run"
part coreaway
docker kill $N-core >/dev/null; sleep 5; docker start $N-core >/dev/null
part coreback
echo "== The Worker is killed in the middle of a run"
part crash
docker kill $W >/dev/null; docker start $W >/dev/null; healthy $W
echo "== Meanwhile the evidence store is down"
docker stop -t 3 $P-s3-gateway-1 >/dev/null
part storage
docker start $P-s3-gateway-1 >/dev/null
echo "== The lost run"
part lost
echo "== A run waits while no Worker is there, then its request is lost"
if [[ $(docker exec $PG psql -U "$POSTGRES_USER" -d "$REAL_DB" -Atc "SELECT count(*) FROM test_runs WHERE status = 'QUEUED'") == 0 ]]; then
  docker stop -t 30 $W >/dev/null
  part unread
  kafka kafka-consumer-groups.sh --group rg.browser-worker.execution --topic rg.execution.run.requested.v1 --reset-offsets --to-latest --execute >/dev/null
  part neverstarted
  docker start $W >/dev/null; healthy $W
  part afterlost
else
  echo "FAIL  Not tried: a real run is queued, and its request would be lost too"; status=1
fi
echo "== Kafka is down"
docker stop -t 20 $K >/dev/null
part kafka
docker start $K >/dev/null; healthy $K
part recovered
verify "$(sql "SELECT count(*) FROM test_runs WHERE status IN ('QUEUED','RUNNING')")" 0 "No run is left hanging"
exit $status
