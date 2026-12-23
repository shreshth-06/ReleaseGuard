#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
(cd apps/buggyshop && { [[ -d node_modules ]] || npm ci --no-audit --no-fund; } && npm run -s build >/dev/null)
network=none; url=()
if [[ ${1:-} == deployed ]]; then
  set -a; . ./.env; set +a
  network=releaseguard_target; url=(http://buggyshop:3001)
fi
exec docker run --rm --init --ipc=host --user pwuser --network "$network" -e RG_QA_EMAIL -e RG_QA_PASSWORD \
  -v "$PWD/apps/buggyshop:/shop:ro" -w /shop mcr.microsoft.com/playwright:v1.66.1-noble \
  node test/ground-truth.ts ${url[@]+"${url[@]}"}
