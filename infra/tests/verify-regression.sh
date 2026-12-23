#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
unset OPENAI_API_KEY LLM_PROVIDER
out=${1:-$(mktemp -d)}; mkdir -p "$out"; out=$(cd "$out" && pwd); chmod 777 "$out"
shop() { infra/compose.sh --profile demo up -d --no-build --wait buggyshop >/dev/null 2>&1; }
configured=${BUGGYSHOP_DEFECTS:-}
N=rg-regression-check; . infra/tests/temporary-stack.sh
WORKER=releaseguard-browser-worker-1
trap 'clean; docker start $WORKER >/dev/null; BUGGYSHOP_DEFECTS=$configured shop || echo "Start the shop again: infra/compose.sh --profile demo up -d buggyshop"' EXIT
(export BUGGYSHOP_DEFECTS=BUG-04; shop)
status=0
verify() { if [[ $1 == "$2" ]]; then echo "PASS  $3"; else echo "FAIL  $3: $1"; status=1; fi; }
sql() { docker exec $PG psql -U "$POSTGRES_USER" -d $DB -Atc "$1"; }
part() {
  docker run --rm -i --ipc=host --user pwuser --network $N -e ADMIN_EMAIL -e ADMIN_PASSWORD -e BASE=http://$N-ui:8080 -e PART="$1" \
    -v "$PWD/apps/buggyshop/node_modules:/work/node_modules:ro" -v "$PWD/frontend/releaseguard-ui/node_modules/axe-core/axe.min.js:/work/axe.js:ro" \
    -v "$PWD/frontend/releaseguard-ui/e2e:/work/e2e:ro" -v "$out:/out" -w /work mcr.microsoft.com/playwright:v1.66.1-noble node e2e/regression.mjs || status=1
}
echo "== A shop with BUG-04, and a fix that does not work"
part broken
echo "== The defect is switched off"
(export BUGGYSHOP_DEFECTS=; shop)
part fixed
echo "== The Browser Worker is away"
docker stop -t 10 $WORKER >/dev/null
part waiting
docker start $WORKER >/dev/null
part recovered
verify "$(sql "SELECT string_agg(evidence || ':' || outcome, ' ' ORDER BY created_at) FROM fix_verifications")" "FAILED:FAILED PASSED:VERIFIED" "The database holds what the results showed and what a person decided"
verify "$(sql "SELECT string_agg(action, ' ' ORDER BY created_at) FROM audit_events WHERE action IN ('REGRESSION_RUN_REQUESTED', 'BUG_FIX_DECIDED')")" \
  "REGRESSION_RUN_REQUESTED BUG_FIX_DECIDED REGRESSION_RUN_REQUESTED BUG_FIX_DECIDED REGRESSION_RUN_REQUESTED" "Every run and decision is in the audit trail, once"
verify "$(sql "SELECT count(*) FROM ai_calls")" 0 "No AI call was made, not even a simulated one"
refuse() { if docker exec $PG psql -U "$POSTGRES_USER" -d $DB -qc "$1" >/dev/null 2>&1; then echo "FAIL  $2"; status=1; else echo "PASS  $2"; fi; }
refuse "UPDATE fix_verifications SET outcome = 'VERIFIED'" "The database refuses to change a decision"
refuse "DELETE FROM regression_runs" "The database refuses to forget why a run was started"
verify "$(docker logs $N-core 2>&1 | grep -c '"level":"ERROR"\| ERROR ' || true)" 0 "Core logged no error"
exit $status
