#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
unset OPENAI_API_KEY LLM_PROVIDER
out=${1:-$(mktemp -d)}; mkdir -p "$out"; out=$(cd "$out" && pwd); chmod 777 "$out"
P=releaseguard; Q=$P-qa-intelligence-1; K=$P-kafka-1
shop() { infra/compose.sh --profile demo up -d --no-build --wait buggyshop >/dev/null 2>&1; }
healthy() { for i in {1..60}; do [[ $(docker inspect -f '{{.State.Health.Status}}' "$1") == healthy ]] && return; sleep 1; done; echo "FAIL  $1 is not healthy again"; status=1; }
configured=${BUGGYSHOP_DEFECTS:-}
N=rg-ml-check; . infra/tests/temporary-stack.sh
finish() {
  docker start $Q >/dev/null; healthy $Q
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
    -v "$PWD/frontend/releaseguard-ui/e2e:/work/e2e:ro" -v "$out:/out" -w /work mcr.microsoft.com/playwright:v1.66.1-noble node e2e/classification.mjs || status=1
}
kafka() { docker exec -i -e KAFKA_HEAP_OPTS=-Xmx128m $K "/opt/kafka/bin/$1" --bootstrap-server localhost:9092 "${@:2}" 2>/dev/null || true; }
consume() { kafka kafka-console-consumer.sh --topic "$1" --from-beginning --timeout-ms 6000 "${@:2}"; }

docker stop -t 15 $N-core >/dev/null; docker rm $N-core >/dev/null
start_core -e CLASSIFICATION_TIMEOUT=PT12S -e RELEASEGUARD_CLASSIFICATIONCHECKDELAY=PT2S
for i in {1..90}; do docker exec $N-ui wget -q -O /dev/null http://127.0.0.1:8080/health/core 2>/dev/null && break; sleep 0.5; done

echo "== The model that runs is the one that was evaluated"
info=$(docker exec $Q python -c "import urllib.request as u; print(u.urlopen('http://127.0.0.1:8000/internal/v1/model-info').read().decode())")
saved() { python3 -c "import json,sys; print(json.load(open('services/qa-intelligence/models/failure-classifier/$1.json'))['$2'])"; }
running() { python3 -c "import json,sys; print(json.loads(sys.argv[1])['$1'])" "$info"; }
verify "$(running modelVersion)" "$(saved evaluation modelVersion)" "Model version $(running modelVersion)"
verify "$(running modelSha256)" "sha256:$(shasum -a 256 services/qa-intelligence/models/failure-classifier/model.joblib | cut -c1-64)" "Model file"

echo "== A shop that is slow only sometimes (BUG-08)"
(export BUGGYSHOP_DEFECTS=BUG-08; shop)
part main
echo "== QA Intelligence is stopped"
docker stop -t 10 $Q >/dev/null
part down
echo "== QA Intelligence is back"
docker start $Q >/dev/null; healthy $Q
part back

echo "== Correlation IDs, repeats and malformed messages"
asked=$(consume rg.failure.classification.requested.v1); answered=$(consume rg.failure.classification.completed.v1)
rows=$(sql "SELECT c.id||' '||r.correlation_id||' '||f.classification_id FROM failure_classifications f JOIN test_run_cases c ON c.id=f.test_run_case_id JOIN test_runs r ON r.id=c.test_run_id WHERE f.status='COMPLETED'")
late=$(python3 -c "import json; print(json.load(open('$out/state.json'))['late'])")
ASKED=$asked ANSWERED=$answered ROWS=$rows LATE=$late python3 - <<'P' || status=1
import json, os
asked = [json.loads(l) for l in os.environ['ASKED'].splitlines() if l.startswith('{')]
answered = [json.loads(l) for l in os.environ['ANSWERED'].splitlines() if l.startswith('{')]
rows = [r.split() for r in os.environ['ROWS'].splitlines()]
late, ok = os.environ['LATE'], True
def check(name, good, detail=''):
    global ok; ok &= good; print(f"{'PASS' if good else 'FAIL'}  {name}{'' if good else ': ' + str(detail)}")
def of(events, result): return [e for e in events if e['payload']['resultId'] == result]
good = [r for r in rows if r[0] != late and len(of(asked, r[0])) == len(of(answered, r[0])) == 1
        and of(asked, r[0])[0]['correlationId'] == of(answered, r[0])[0]['correlationId'] == r[1]
        and of(answered, r[0])[0]['causationId'] == of(asked, r[0])[0]['eventId'] and of(answered, r[0])[0]['payload']['classificationId'] == r[2]]
check(f'One question, one answer and the correlation ID of the run for all {len(rows) - 1} results', len(good) == len(rows) - 1 >= 9, (len(good), len(rows)))
numbers = {e['payload']['classificationId'] for e in of(answered, late)}
check('The question asked twice has two answers with one number, and one is stored', len(of(asked, late)) == len(of(answered, late)) == 2 and len(numbers) == 1 and sum(r[0] == late for r in rows) == 1, (len(of(asked, late)), len(of(answered, late)), numbers))
text = json.dumps(asked)
check('No account, address or evidence path is in the questions', not any(w in text for w in ('RG_QA', 'http://', 'objectKey', 'signature')))
P
mark=$(uuidgen | tr '[:upper:]' '[:lower:]')
before=$(sql "SELECT count(*) FROM failure_classifications")
one=$(grep -F "$late" <<<"$asked" | head -1)
ONE=$one MARK=$mark python3 - <<'P' | kafka kafka-console-producer.sh --topic rg.failure.classification.requested.v1 --reader-property parse.key=true --reader-property 'key.separator=|' >/dev/null
import copy, json, os, uuid
e, m = json.loads(os.environ['ONE']), os.environ['MARK']
def out(change=None, text=None):
    x = copy.deepcopy(e); x['payload']['resultId'] = str(uuid.uuid4())
    if change: change(x['payload'])
    print(f'{m}|{text or json.dumps(x, ensure_ascii=False)}')
out(text='not json')
out(lambda p: p.pop('failure'))
out(lambda p: p.update(command='rm'))
out(lambda p: p['failure'].update(durationMs='1'))
out(lambda p: p.update(history=p['history'][:1] * 11))
out()
P
sleep 3
dead=$(consume rg.dlq.failure.classification.requested.v1 --formatter-property print.key=true --formatter-property print.headers=true | grep -aF "$mark" || true)
verify "$(grep -c 'rg-error-code:CONTRACT_VIOLATION' <<<"$dead" || true)" 5 "Five malformed questions go to the DLQ"
verify "$(grep -c 'rg-consumer-group:rg.qa-intelligence.classification' <<<"$dead" || true)" 5 "The DLQ names who refused them"
verify "$(docker inspect -f '{{.State.Health.Status}} {{.RestartCount}}' $Q)" "healthy 0" "QA Intelligence did not fall over"
verify "$(sql "SELECT count(*) FROM failure_classifications")" "$before" "An answer about an unknown result is not stored"
verify "$(sql "SELECT count(*) FROM failure_classifications WHERE status <> 'COMPLETED'")" 0 "Nothing is left unanswered"

echo "== What QA Intelligence has"
verify "$(docker exec $Q printenv | grep -ciE 'postgres|redis|password|secret|api_key|s3_|openai|signing|_email' || true)" 0 "No database address, password or key in its environment"
verify "$(docker exec $Q python -c "import importlib.util as u; print([m for m in ('psycopg','psycopg2','asyncpg','sqlalchemy','redis','openai','anthropic','torch','tensorflow') if u.find_spec(m)])")" "[]" "No database, Redis, LLM or deep learning library"
verify "$(docker inspect -f '{{len .Mounts}} {{.HostConfig.ReadonlyRootfs}} {{.Config.User}}' $Q)" "0 true 10001" "No mounted files, a read-only disk and an ordinary user"
verify "$(docker logs $Q 2>&1 | grep -c "$(sql "SELECT correlation_id FROM test_runs ORDER BY queued_at LIMIT 1")" || true)" 1 "Its log has the correlation ID of the run"
exit $status
