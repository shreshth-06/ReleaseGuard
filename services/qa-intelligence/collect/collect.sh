#!/usr/bin/env bash
set -euo pipefail
ROUND=${1:?Give the collection, 1 or 2}
cd "$(dirname "$0")/../../.."
export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
QA=services/qa-intelligence; NET=rg-collect; PARTS=2; out=$(mktemp -d)
shops=(shop-none); for i in 1 2 3 4 5 6 7 8; do shops+=("shop-bug-0$i"); done
clean() { docker rm -f $NET-faults $NET-1 $NET-2 "${shops[@]/#/$NET-}" >/dev/null 2>&1 || true; docker network rm $NET >/dev/null 2>&1 || true; rm -rf "${out:?}"; }
trap clean EXIT
docker build -q --target browser-test -t releaseguard/browser-worker:test -f services/browser-worker/Dockerfile . >/dev/null
docker build -q -t releaseguard/buggyshop:test -f apps/buggyshop/Dockerfile . >/dev/null
docker network create --internal $NET >/dev/null
account=(-e RG_QA_EMAIL=qa.shopper@buggyshop.example -e "RG_QA_PASSWORD=$(openssl rand -hex 16)")
for s in "${shops[@]}"; do
  bug=$(tr '[:lower:]' '[:upper:]' <<<"${s#shop-}"); [[ $bug == NONE ]] && bug=
  docker run -d --name "$NET-$s" --network $NET --network-alias "$s" --read-only --cap-drop ALL --memory 128m -e "BUGGYSHOP_DEFECTS=$bug" -e BUGGYSHOP_SEED=8 "${account[@]}" releaseguard/buggyshop:test >/dev/null
done
aliases=(--network-alias f-stopped); while read -r name; do aliases+=(--network-alias "f-$name"); done < <(docker run --rm -v "$PWD/$QA/collect:/c:ro" --entrypoint node releaseguard/buggyshop:test /c/faults.mjs names)
docker run -d --name $NET-faults --network $NET "${aliases[@]}" --read-only --cap-drop ALL --memory 256m -e SHOP_HOST=shop-none -v "$PWD/$QA/collect:/c:ro" --entrypoint node releaseguard/buggyshop:test /c/faults.mjs >/dev/null
python3 $QA/collect/scenarios.py "$ROUND" > "$out/scenarios.json"; chmod 755 "$out"
sleep 2
pids=()
for ((i = 1; i <= PARTS; i++)); do
  docker run --rm --init --name $NET-$i --network $NET --read-only --tmpfs /tmp:size=512m --cap-drop ALL --security-opt no-new-privileges:true --memory 2g --pids-limit 1024 \
    "${account[@]}" -v "$out/scenarios.json:/scenarios.json:ro" --entrypoint java releaseguard/browser-worker:test -Dplaywright.cli.dir=/opt/playwright-driver \
    -cp "target/test-classes:target/classes:target/deps/*" com.releaseguard.worker.runs.FailureCollector /scenarios.json $((i - 1)) $PARTS > "$out/$i.log" 2>&1 & pids+=($!)
done
bad=0; for p in "${pids[@]}"; do wait "$p" || bad=1; done
[[ $bad == 0 ]] || { tail -20 "$out"/*.log; exit 1; }
python3 $QA/collect/merge.py "$out" $QA/datasets/failure-classification/real.jsonl "$ROUND"
