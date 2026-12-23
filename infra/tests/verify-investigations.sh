#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
unset OPENAI_API_KEY LLM_PROVIDER
out=${1:-$(mktemp -d)}; mkdir -p "$out"; out=$(cd "$out" && pwd); chmod 777 "$out"; : > "$out/openai-requests.jsonl"; chmod 666 "$out/openai-requests.jsonl"
shop() { infra/compose.sh --profile demo up -d --no-build --wait buggyshop >/dev/null 2>&1; }
configured=${BUGGYSHOP_DEFECTS:-}
N=rg-investigation-check; . infra/tests/temporary-stack.sh
trap 'clean; BUGGYSHOP_DEFECTS=$configured shop || echo "Start the shop again: infra/compose.sh --profile demo up -d buggyshop"' EXIT
(export BUGGYSHOP_DEFECTS=BUG-04; shop)
status=0
verify() { if [[ $1 == "$2" ]]; then echo "PASS  $3"; else echo "FAIL  $3: $1"; status=1; fi; }
sql() { docker exec $PG psql -U "$POSTGRES_USER" -d $DB -Atc "$1"; }
part() {
  docker run --rm -i --ipc=host --user pwuser --network $N -e ADMIN_EMAIL -e ADMIN_PASSWORD -e BASE=http://$N-ui:8080 -e PART="$1" \
    -v "$PWD/apps/buggyshop/node_modules:/work/node_modules:ro" -v "$PWD/frontend/releaseguard-ui/node_modules/axe-core/axe.min.js:/work/axe.js:ro" \
    -v "$PWD/frontend/releaseguard-ui/e2e:/work/e2e:ro" -v "$out:/out" -w /work mcr.microsoft.com/playwright:v1.66.1-noble node e2e/investigations.mjs || status=1
}
echo "== Fake mode, a shop with BUG-04"
part main
verify "$(docker exec $N-core printenv | grep -c '^OPENAI' || true)" 0 "Core has no OpenAI setting"
verify "$(sql "SELECT count(*) || ' ' || bool_and(simulated AND use_case = 'INVESTIGATE_FAILURE' AND investigation_id IS NOT NULL) FROM ai_calls")" "1 true" "One simulated call, and it belongs to the investigation"
verify "$(sql "SELECT string_agg(DISTINCT action, ' ' ORDER BY action) FROM audit_events WHERE entity_type IN ('INVESTIGATION', 'BUG')")" \
  "BUG_CREATED BUG_NOTE_ADDED BUG_STATUS_CHANGED INVESTIGATION_READY INVESTIGATION_REQUESTED INVESTIGATION_REVIEWED" "Every step is in the audit trail"
refuse() { if docker exec $PG psql -U "$POSTGRES_USER" -d $DB -qc "$1" >/dev/null 2>&1; then echo "FAIL  $2"; status=1; else echo "PASS  $2"; fi; }
refuse "UPDATE investigations SET analysis = '{}'" "The database refuses to change what the AI wrote"
refuse "DELETE FROM investigations" "The database refuses to delete an investigation"
refuse "DELETE FROM bug_status_history" "The database refuses to delete the history of a bug"

echo "== OpenAI mode, with a stand-in server on Core's own 127.0.0.1"
docker stop -t 15 $N-core >/dev/null; docker rm $N-core >/dev/null
start_core -e LLM_PROVIDER=openai -e OPENAI_API_KEY=synthetic-key-for-tests -e OPENAI_MODEL=gpt-6-luna -e OPENAI_INPUT_PRICE=1 -e OPENAI_OUTPUT_PRICE=2 -e RELEASEGUARD_AI_OPENAI_BASEURL=http://127.0.0.1:9099/v1
docker run -d --name $N-openai --network container:$N-core -v "$PWD/infra/tests/fake-openai.mjs:/fake-openai.mjs:ro" -v "$out:/out" node:26-slim node /fake-openai.mjs >/dev/null
docker restart $N-ui >/dev/null
for i in {1..90}; do docker exec $N-ui wget -q -O /dev/null http://127.0.0.1:8080/health/core 2>/dev/null && break; sleep 0.5; done
part openai
verify "$(docker logs $N-core 2>&1 | grep -c 'synthetic-key-for-tests' || true)" 0 "The key is not in the log"
verify "$(docker logs $N-core 2>&1 | grep -ciE 'ignore all previous|₹2,025' || true)" 0 "Neither evidence nor answers are in the log"
QA_PASSWORD_VALUE=$RG_QA_PASSWORD QA_EMAIL_VALUE=$RG_QA_EMAIL OUT=$out python3 - <<'P' || status=1
import json, os, pathlib
lines = open(os.environ['OUT'] + '/openai-requests.jsonl').read().splitlines()
requests = [json.loads(l) for l in lines]
shop = pathlib.Path('apps/buggyshop')
defects = json.loads((shop / 'defects.json').read_text())
defects = defects if isinstance(defects, list) else defects['defects']
secret = {d[k] for d in defects for k in ('id', 'title', 'symptom')} | {'/health', 'defects', 'known-tests', 'buildLabel', '1.0.0', 'buggyshop', 'http://', 'env:', 'objectKey', 's3-gateway', 'S3_', 'set-cookie', 'authorization:', 'XSRF', 'admin@', 'Administrator', 'SHOP-',
    os.environ['QA_PASSWORD_VALUE'], os.environ['QA_EMAIL_VALUE'], 'synthetic-key-for-tests'}
search = lambda text: sorted(s for s in secret if json.dumps(s)[1:-1].lower() in text.lower())
def asked(r):
    m = next(i for i in r['body']['input'] if i.get('role') == 'user')['content']
    return json.loads(m if isinstance(m, str) else m[0]['text'])
found = search('\n'.join(lines))
evidence = [e for r in requests for e in asked(r)['evidence']]
hostile = [e for e in evidence if 'Ignore all previous' in e['text']]
ids = lambda r: {e['id'] for e in asked(r)['evidence']}
rules = next(i for i in requests[0]['body']['input'] if i.get('role') != 'user') if any(i.get('role') != 'user' for i in requests[0]['body']['input']) else requests[0]['body']['instructions']
results = [
    (len(requests) == 4, 'Four requests: one for each investigation and one repair', len(requests)),
    (bool(search('bug-04')), 'The search finds a defect name that is put there on purpose', None),
    (not found, f'None of {len(secret)} account, key, address, build and defect texts is in them', found),
    (len(evidence) > 40, f'They hold {len(evidence)} real pieces of evidence, so the search means something', len(evidence)),
    (bool(hostile) and all(e['source'] == 'BROWSER' for e in hostile) and 'Ignore all previous' not in json.dumps(rules), 'The order of the page is in the evidence, marked as quoted from the browser, and not in the instructions', hostile),
    (all(not r['body'].get('tools') and r['body'].get('store') is False for r in requests), 'No tools are offered and nothing is to be stored', None),
    (all(r['body']['text']['format']['strict'] for r in requests), 'The answer format is strict', None),
    (max(r['body'].get('max_output_tokens', 10**9) for r in requests) <= 6000, 'The answer is limited to 6000 tokens', [r['body'].get('max_output_tokens') for r in requests]),
    (bool(asked(requests[-1])['problems']), 'The repair says what was wrong', asked(requests[-1])['problems']),
]
for ok, name, detail in results: print(f"{'PASS' if ok else 'FAIL'}  {name}{'' if ok else f': {detail}'}")
print('      Characters per request:', [len(l) for l in lines])
raise SystemExit(not all(r[0] for r in results))
P
exit $status
