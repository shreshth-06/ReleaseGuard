#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
N=rg-signin-check; . infra/tests/temporary-stack.sh
failures=0; checks=0
check() { [[ $# == 3 ]] || { echo "FAIL  broken check: $1"; failures=$((failures + 1)); return; }; checks=$((checks + 1)); if [[ $2 == "$3" ]]; then echo "PASS  $1 ($2)"; else echo "FAIL  $1: got '$2', expected '$3'"; failures=$((failures + 1)); fi; }
export GOOD=$ADMIN_PASSWORD
for c in a b; do
  docker run -d --name $N-$c --network $N -e GOOD --entrypoint sleep -v "$PWD/infra/tests/signin_attempts.py:/t.py:ro" releaseguard/qa-intelligence:0.1.0 600 >/dev/null
done
try() { local from=$1; shift; docker exec $N-$from python /t.py "$@"; }
fresh() { docker exec releaseguard-redis-1 sh -c 'REDISCLI_AUTH=$1 redis-cli -n $2 flushdb' _ "$REDIS_PASSWORD" $RDB >/dev/null; }
ui=http://$N-ui:8080; core=http://core-service:8080; me=$ADMIN_EMAIL

echo "== One account"
check "20 guesses at once from client A" "$(try a $ui "$me" wrong-password 20 20)" "401x5 429x15"
check "Client A is now blocked for that account, even with the right password" "$(try a $ui "$me" "" 1 1)" 429x1
check "The same person signs in from client B" "$(try b $ui "$me" "" 1 1)" 200x1
check "Other accounts still work from client A (wrong password is judged, not blocked)" "$(try a $ui other@releaseguard.example wrong 1 1)" 401x1

fresh; echo "== One address, many accounts"
check "130 guesses at 130 accounts from client A" "$(try a $ui 'user-#@releaseguard.example' wrong 130 10)" "401x100 429x30"
check "Client A is blocked" "$(try a $ui "$me" "" 1 1)" 429x1
check "Client B is not affected" "$(try b $ui "$me" "" 1 1)" 200x1
check "5 correct sign-ins at once from client B" "$(try b $ui "$me" "" 5 5)" 200x5

fresh; echo "== Invented addresses"
check "Through the UI, forged headers do not reset the count" "$(try a $ui 'user-#@releaseguard.example' wrong 130 10 forge)" "401x100 429x30"
fresh
check "Straight to Core, forged headers are ignored" "$(try a $core 'user-#@releaseguard.example' wrong 130 10 forge)" "401x100 429x30"
check "Client B is still not affected" "$(try b $ui "$me" "" 1 1)" 200x1

fresh; echo "== Both clients at the same time"
try a $ui "$me" wrong 40 10 > /tmp/$N-a & attack=$!
check "Client B signs in 10 times during an attack from A" "$(for i in 1 2 3 4 5 6 7 8 9 10; do try b $ui "$me" "" 1 1; done | sort | uniq -c | xargs)" "10 200x1"
wait $attack
check "The attack itself got 5 tries" "$(cat /tmp/$N-a; rm /tmp/$N-a)" "401x5 429x35"
echo; echo "$checks checks, $failures failed"
[[ $failures == 0 ]]
