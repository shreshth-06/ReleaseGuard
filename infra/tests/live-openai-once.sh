#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
mode=${1:-rehearse}; ANSWER=${2:-}; export ANSWER
set -a; . ./.env; set +a
case $mode in
  real)
    [[ -n ${OPENAI_API_KEY:-} ]] || { echo "OPENAI_API_KEY is not in .env. Nothing was sent."; exit 2; }
    out=docs/acceptance/m5-evidence/live-openai; upstream=https://api.openai.com
    [[ ! -e $out/USED ]] || { echo "The one request was already used. Nothing was sent."; exit 2; } ;;
  rehearse) out=$(mktemp -d); upstream=http://127.0.0.1:9099; OPENAI_API_KEY=synthetic-key-for-rehearsal ;;
  *) echo "Use rehearse or real."; exit 2 ;;
esac
export OPENAI_API_KEY; mkdir -p "$out"; out=$(cd "$out" && pwd); chmod 777 "$out"
private=$(mktemp -d)
N=rg-live-check; . infra/tests/temporary-stack.sh
trap 'clean; docker network rm $N-out >/dev/null 2>&1 || true; rm -rf "$private"; chmod 755 "$out"' EXIT
docker network rm $N-out >/dev/null 2>&1 || true

python3 - > "$private/forbidden.json" <<'P'
import json, os, pathlib, re
names = [l.split('=')[0].replace('export ', '').strip() for l in open('.env') if re.match(r'\s*(export )?[A-Z_0-9]+=', l)]
texts = {os.environ[n] for n in names if re.search('PASSWORD|SECRET|KEY|EMAIL', n) and len(os.environ.get(n, '')) >= 8}
texts |= {os.environ['OPENAI_API_KEY'], os.environ['ADMIN_PASSWORD'], os.environ['ADMIN_EMAIL'], '/health', 'known-test', 'defects.json', 'buildLabel', 'http://buggyshop', 'env:', 'RG_QA'}
shop = pathlib.Path('apps/buggyshop')
defects = json.loads((shop / 'defects.json').read_text())
texts |= {d[k] for d in defects for k in ('id', 'title', 'symptom', 'knownTest')}
for f in (shop / 'known-tests').glob('*.json'):
    plan = json.loads(f.read_text())
    texts |= {plan[k] for k in ('title', 'description', 'objective') if isinstance(plan.get(k), str) and len(plan[k]) > 5}
print(json.dumps(sorted(texts)))
P

docker stop -t 15 $N-core >/dev/null; docker rm $N-core >/dev/null
start_core -e LLM_PROVIDER=openai -e OPENAI_API_KEY -e OPENAI_MODEL=gpt-6-luna -e OPENAI_REASONING_EFFORT=none \
  -e OPENAI_INPUT_PRICE=0.10 -e OPENAI_OUTPUT_PRICE=0.50 -e RELEASEGUARD_AI_OPENAI_BASEURL=http://127.0.0.1:9100/v1 \
  -e LLM_MAX_RETRIES=0 -e LLM_MAX_REPAIRS=0 -e LLM_MAX_TESTS=2 -e LLM_WORKSPACE_DAILY_LIMIT=1 -e LLM_USER_HOURLY_LIMIT=1 \
  -e LLM_MAX_INPUT_SIZE=8000 -e LLM_MAX_OUTPUT_TOKENS=6000 -e LLM_TIMEOUT_SECONDS=120
if [[ $mode == real ]]; then
  docker network create $N-out >/dev/null; docker network connect $N-out $N-core
else
  docker run -d --name $N-openai --network container:$N-core -e ANSWER -v "$PWD/infra/tests/fake-openai.mjs:/f.mjs:ro" -v "$private:/out" node:26-slim node /f.mjs >/dev/null
fi
docker run -d --name $N-gate --network container:$N-core --restart no -e UPSTREAM=$upstream -v "$PWD/infra/tests/one-request-gate.mjs:/g.mjs:ro" \
  -v "$private/forbidden.json:/run/forbidden.json:ro" -v "$out:/out" node:26-slim node /g.mjs >/dev/null
docker restart $N-ui >/dev/null
status=0
docker run --rm --ipc=host --user pwuser --network $N -e ADMIN_EMAIL -e ADMIN_PASSWORD -e BASE=http://$N-ui:8080 -e PART=live \
  -v "$PWD/apps/buggyshop/node_modules:/work/node_modules:ro" -v "$PWD/frontend/releaseguard-ui/node_modules/axe-core/axe.min.js:/work/axe.js:ro" \
  -v "$PWD/frontend/releaseguard-ui/e2e:/work/e2e:ro" -v "$out:/out" -w /work mcr.microsoft.com/playwright:v1.66.1-noble node e2e/generation.mjs || status=1
docker exec $PG psql -U "$POSTGRES_USER" -d $DB -Atc "SELECT json_build_object(
  'job', (SELECT row_to_json(j) FROM (SELECT status, error_code, refused, provider, model, simulated, prompt_version FROM generation_jobs) j),
  'calls', (SELECT coalesce(json_agg(c), '[]') FROM (SELECT provider, model, simulated, request_id, input_tokens, output_tokens, estimated_cost_usd, outcome, latency_ms, correlation_id FROM ai_calls) c),
  'tests', (SELECT coalesce(json_agg(t), '[]') FROM (SELECT c.display_key, v.title, v.status, v.approved_by AS reviewed_by FROM test_cases c JOIN test_case_versions v ON v.test_case_id = c.id) t),
  'elements', (SELECT json_agg(e) FROM (SELECT element_key AS key, route, match_count AS matches, verification FROM discovered_elements) e))" > "$out/core.json"
[[ -s $out/response.json ]] && { services/qa-intelligence/.venv/bin/python infra/tests/check-live-answer.py "$out" || status=1; } || { echo "FAIL  no request was sent"; status=1; }
docker logs $N-core > "$private/core.log" 2>&1
if K=$OPENAI_API_KEY python3 -c 'import os,pathlib,sys; k=os.environ["K"].encode(); sys.exit(any(k in p.read_bytes() for d in sys.argv[1:] for p in pathlib.Path(d).rglob("*") if p.is_file() and p.name != "forbidden.json"))' "$out" "$private"; then
  echo "PASS  The key is in no log and no saved file"; else echo "FAIL  The key was written somewhere"; status=1; fi
grep -E "AI provider|AI call|Generation .* failed" "$private/core.log" | cut -c1-330
echo "Results: $out"
exit $status
