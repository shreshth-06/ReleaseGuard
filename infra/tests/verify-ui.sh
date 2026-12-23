#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
out=${1:-$(mktemp -d)}; mkdir -p "$out"; out=$(cd "$out" && pwd)
N=rg-ui-check; . infra/tests/temporary-stack.sh
status=0
for part in ${UI_CHECKS:-workspace keyboard}; do
echo "== $part"
docker run --rm --network $N --ipc=host --user pwuser -e ADMIN_EMAIL -e ADMIN_PASSWORD -e BASE=http://$N-ui:8080 \
  -v "$PWD/apps/buggyshop/node_modules:/work/node_modules:ro" -v "$PWD/frontend/releaseguard-ui/node_modules/axe-core/axe.min.js:/work/axe.js:ro" \
  -v "$PWD/frontend/releaseguard-ui/e2e:/work/e2e:ro" -v "$out:/out" -w /work mcr.microsoft.com/playwright:v1.66.1-noble node e2e/$part.mjs || status=1
done
exit $status
