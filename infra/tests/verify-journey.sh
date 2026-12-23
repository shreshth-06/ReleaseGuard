#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
unset OPENAI_API_KEY LLM_PROVIDER
out=${1:-$(mktemp -d)}; mkdir -p "$out"; out=$(cd "$out" && pwd); chmod 777 "$out"
shop() { infra/compose.sh --profile demo up -d --no-build --wait buggyshop >/dev/null 2>&1; }
configured=${BUGGYSHOP_DEFECTS:-}
N=rg-journey; . infra/tests/temporary-stack.sh
trap 'clean; BUGGYSHOP_DEFECTS=$configured shop || echo "Start the shop again: infra/compose.sh --profile demo up -d buggyshop"' EXIT
status=0
part() {
  docker run --rm -i --ipc=host --user pwuser --network $N -e ADMIN_EMAIL -e ADMIN_PASSWORD -e BASE=http://$N-ui:8080 -e PART="$1" \
    -v "$PWD/frontend/releaseguard-ui/node_modules/axe-core/axe.min.js:/work/axe.js:ro" \
    -v "$PWD/apps/buggyshop/node_modules:/work/node_modules:ro" -v "$PWD/frontend/releaseguard-ui/e2e:/work/e2e:ro" -v "$out:/out" -w /work mcr.microsoft.com/playwright:v1.66.1-noble node e2e/${2:-journey}.mjs || status=1
}
echo "== A shop with BUG-04"
(export BUGGYSHOP_DEFECTS=BUG-04; shop); part defect
echo "== The defect is gone"
(export BUGGYSHOP_DEFECTS=; shop); part repaired
echo "== Every page: keyboard, focus, names, contrast, narrow and enlarged windows"
part all accessibility
errors=$(docker logs $N-core 2>&1 | grep -c ' ERROR ' || true)
if [[ $errors == 0 ]]; then echo "PASS  Core logged no error"; else echo "FAIL  Core logged $errors errors"; status=1; fi
exit $status
