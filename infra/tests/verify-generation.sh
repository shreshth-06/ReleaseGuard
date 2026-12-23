#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
unset OPENAI_API_KEY LLM_PROVIDER
out=${1:-$(mktemp -d)}; mkdir -p "$out"; out=$(cd "$out" && pwd); rm -f "$out/openai-requests.jsonl"; touch "$out/openai-requests.jsonl"; chmod 666 "$out/openai-requests.jsonl"
shop() { infra/compose.sh --profile demo up -d --no-build --wait buggyshop >/dev/null 2>&1; }
configured=${BUGGYSHOP_DEFECTS:-}
N=rg-generation-check; . infra/tests/temporary-stack.sh
trap 'clean; BUGGYSHOP_DEFECTS=$configured shop || echo "Start the shop again: infra/compose.sh --profile demo up -d buggyshop"' EXIT
(export BUGGYSHOP_DEFECTS=BUG-01,BUG-02,BUG-03,BUG-04,BUG-05,BUG-06,BUG-07,BUG-08; shop)
status=0
verify() { if [[ $1 == "$2" ]]; then echo "PASS  $3"; else echo "FAIL  $3: $1"; status=1; fi; }
sql() { docker exec $PG psql -U "$POSTGRES_USER" -d $DB -Atc "$1"; }
ui() { docker run --rm -i --ipc=host --user pwuser --network $N -e ADMIN_EMAIL -e ADMIN_PASSWORD -e BASE=http://$N-ui:8080 -e PART="${1:-}" \
  -v "$PWD/apps/buggyshop/node_modules:/work/node_modules:ro" -v "$PWD/frontend/releaseguard-ui/node_modules/axe-core/axe.min.js:/work/axe.js:ro" \
  -v "$PWD/frontend/releaseguard-ui/e2e:/work/e2e:ro" -v "$out:/out" -w /work mcr.microsoft.com/playwright:v1.66.1-noble node e2e/generation.mjs; }
echo "== Fake mode"
ui || status=1
verify "$(docker exec $N-core printenv | grep -c '^OPENAI' || true)" 0 "Core has no OpenAI setting"
verify "$(docker logs $N-core 2>&1 | grep -c 'AI provider: fake')" 1 "Core says that it is in fake mode"
verify "$(sql "SELECT count(*) > 0 AND bool_and(simulated AND provider = 'fake' AND estimated_cost_usd IS NULL) FROM ai_calls")" t "Every recorded call is simulated and free"
verify "$(docker inspect -f '{{range $k, $v := .NetworkSettings.Networks}}{{$k}} {{end}}' $N-core | xargs -n1 docker network inspect -f '{{.Internal}}' | sort -u)" true "Core had only networks without internet"
verify "$(sql "SELECT bool_and(build_label LIKE '%BUG-08%') FROM worker_tasks WHERE type = 'DISCOVERY'")" t "The discovered shop had every defect on, and Core's database knows it"

echo "== OpenAI mode, with a stand-in server on Core's own 127.0.0.1"
docker stop -t 15 $N-core >/dev/null; docker rm $N-core >/dev/null
start_core -e LLM_PROVIDER=openai -e OPENAI_API_KEY=synthetic-key-for-tests -e OPENAI_MODEL=gpt-6-luna -e RELEASEGUARD_AI_OPENAI_BASEURL=http://127.0.0.1:9099/v1
docker run -d --name $N-openai --network container:$N-core -v "$PWD/infra/tests/fake-openai.mjs:/fake-openai.mjs:ro" -v "$out:/out" node:26-slim node /fake-openai.mjs >/dev/null
docker restart $N-ui >/dev/null
ui openai || status=1
verify "$(wc -l < "$out/openai-requests.jsonl" | tr -d ' ')" 1 "Exactly one request was sent, to the stand-in"
verify "$(docker logs $N-core 2>&1 | grep -c 'synthetic-key-for-tests' || true)" 0 "The key is not in the log"
QA_PASSWORD_VALUE=$RG_QA_PASSWORD QA_EMAIL_VALUE=$RG_QA_EMAIL OUT=$out python3 - <<'P' || status=1
import json, os, pathlib, re
sent = open(os.environ['OUT'] + '/openai-requests.jsonl').read()
request = json.loads(sent)
shop = pathlib.Path('apps/buggyshop')
defects = json.loads((shop / 'defects.json').read_text())
defects = defects if isinstance(defects, list) else defects['defects']
def texts(value, key=''):
    if isinstance(value, dict):
        for k, v in value.items(): yield from texts(v, k)
    elif isinstance(value, list):
        for v in value: yield from texts(v, key)
    elif isinstance(value, str): yield key, value
secret = {d[k] for d in defects for k in ('id', 'title', 'symptom', 'knownTest')}
for f in (shop / 'known-tests').glob('*.json'):
    secret |= {v for k, v in texts(json.loads(f.read_text())) if k in ('title', 'description', 'objective', 'defectId', 'id') and len(v) > 5}
secret |= {'/health', 'defects', 'known-tests', 'buildLabel', 'http://buggyshop', 'env:', os.environ['QA_PASSWORD_VALUE'], os.environ['QA_EMAIL_VALUE'], 'synthetic-key-for-tests'}
search = lambda text: sorted(s for s in secret if json.dumps(s)[1:-1].lower() in text.lower())
found = search(sent)
prompt = json.loads(next(i for i in request['body']['input'] if i.get('role') == 'user')['content']) if isinstance(next(i for i in request['body']['input'] if i.get('role') == 'user')['content'], str) else json.loads(next(i for i in request['body']['input'] if i.get('role') == 'user')['content'][0]['text'])
results = [(search(sent + 'bug-04') == ['BUG-04'] or bool(found), 'The search finds a defect name that is put there on purpose', search(sent + 'bug-04')),
           (not found and len(secret) > 30, f'None of {len(secret)} defect, health, secret and account texts is in the request', found),
           (len(prompt['elements']) > 20, f"The request holds {len(prompt['elements'])} real elements, so the search means something", len(prompt['elements'])),
           (request['authorised'] and request['path'] == '/v1/responses' and not request['body'].get('tools'), 'It follows the Responses API and offers no tools', request['path'])]
for ok, name, detail in results: print(f"{'PASS' if ok else 'FAIL'}  {name}{'' if ok else f': {detail}'}")
raise SystemExit(not all(r[0] for r in results))
P

echo "== Core's image"
docker run --rm --entrypoint sh releaseguard/core-service:0.1.0 -c 'find / -xdev \( -name "defects.json" -o -path "*known-tests*" \) 2>/dev/null; env' > "$out/image.txt"
verify "$(grep -cE 'defects.json|known-tests|BUGGYSHOP_|OPENAI_API_KEY' "$out/image.txt" || true)" 0 "No registry, known test, shop setting or AI key in the image"
docker run --rm --entrypoint sh releaseguard/core-service:0.1.0 -c 'cat $(find / -xdev -name "*.jar" -path "*app*" 2>/dev/null | head -50)' > "$out/app.bin" 2>/dev/null || true
verify "$(python3 -c "
import io,sys,zipfile,re
d=open('$out/app.bin','rb').read(); print('bytes' if len(d)>1000 else 'empty', len(re.findall(rb'defects\.json|known-tests/BUG',d)))")" "bytes 0" "Nor inside the application archive"
rm -f "$out/app.bin" "$out/image.txt"
exit $status
