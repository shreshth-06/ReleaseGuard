#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
export PATH="/Applications/Docker.app/Contents/Resources/bin:$PATH"
NET=rg-browser-test
SHOPS=(none BUG-01 BUG-02 BUG-03 BUG-04 BUG-05 BUG-06 BUG-07 BUG-08)
names=(); for d in "${SHOPS[@]}"; do names+=("shop-$(tr '[:upper:]' '[:lower:]' <<<"$d")"); done
trap 'docker rm -f $NET "${names[@]}" >/dev/null 2>&1 || true; docker network rm $NET >/dev/null 2>&1 || true' EXIT
docker build -q --target browser-test -t releaseguard/browser-worker:test -f services/browser-worker/Dockerfile . >/dev/null
docker build -q -t releaseguard/buggyshop:test -f apps/buggyshop/Dockerfile . >/dev/null
docker network create --internal $NET >/dev/null
account=(-e RG_QA_EMAIL=qa.shopper@buggyshop.example -e "RG_QA_PASSWORD=$(openssl rand -hex 16)")
for i in "${!SHOPS[@]}"; do
  docker run -d --name "${names[i]}" --network $NET --read-only --cap-drop ALL --memory 128m \
    -e "BUGGYSHOP_DEFECTS=$([[ ${SHOPS[i]} == none ]] || echo "${SHOPS[i]}")" -e BUGGYSHOP_SEED=8 "${account[@]}" releaseguard/buggyshop:test >/dev/null
done
OUT=$(mktemp -d)
trap 'docker rm -f $NET-{BrowserLimits,CaseRunner,KnownTests} "${names[@]}" >/dev/null 2>&1 || true; docker network rm $NET >/dev/null 2>&1 || true; rm -rf "$OUT"' EXIT
pids=()
for group in BrowserLimits CaseRunner KnownTests; do
  docker run --rm --init --name "$NET-$group" --network $NET --read-only --tmpfs /tmp:size=512m --cap-drop ALL \
    --security-opt no-new-privileges:true --memory 2g --pids-limit 1024 "${account[@]}" \
    -v "$PWD/apps/buggyshop/known-tests:/app/buggyshop/known-tests:ro" -v "$PWD/apps/buggyshop/defects.json:/app/buggyshop/defects.json:ro" \
    releaseguard/browser-worker:test "--include-classname=.*${group}Test" --fail-if-no-tests --config=junit.jupiter.execution.parallel.enabled=true \
    --config=junit.jupiter.execution.parallel.config.strategy=fixed --config=junit.jupiter.execution.parallel.config.fixed.parallelism=3 >"$OUT/$group" 2>&1 &
  pids+=($!)
done
bad=0
for p in "${pids[@]}"; do wait "$p" || bad=1; done
cat "$OUT"/*
echo
awk '/tests successful/ {ok += $2} /tests failed/ {no += $2} END {print ok " browser tests passed, " no " failed"; exit ok == 0}' "$OUT"/* || bad=1
exit $bad
