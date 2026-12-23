#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
real=$POSTGRES_DB
N=rg-recovery-check; . infra/tests/temporary-stack.sh
failures=0; checks=0
check() { [[ $# == 3 ]] || { echo "FAIL  broken check: $1"; failures=$((failures + 1)); return; }; checks=$((checks + 1)); if [[ $2 == "$3" ]]; then echo "PASS  $1"; else echo "FAIL  $1: got '$2', expected '$3'"; failures=$((failures + 1)); fi; }
sql() { docker exec $PG psql -U "$POSTGRES_USER" -d "$1" -Atc "$2"; }
users() { sql "$1" "select md5(string_agg(u::text, '|' order by id)) from users u"; }
docker run -d --name $N-web --network $N --entrypoint sleep releaseguard/qa-intelligence:0.1.0 600 >/dev/null
docker exec -i $N-web sh -c 'cat > /tmp/c.py' <<'P'
"""c.py <cookie file> <method> <path> [json]: prints the status and the wanted part of the answer."""
import http.cookiejar, json, os, sys, urllib.error, urllib.request
jar = http.cookiejar.MozillaCookieJar(sys.argv[1])
if os.path.exists(sys.argv[1]): jar.load(ignore_discard=True)
web = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
def call(method, path, body=None):
    headers = {"Content-Type": "application/json"} | {"X-XSRF-TOKEN": c.value for c in jar if c.name == "XSRF-TOKEN"}
    try:
        r = web.open(urllib.request.Request(os.environ["UI"] + "/api/v1" + path, body and body.encode(), headers, method=method))
        return r.status, r.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()
if not any(c.name == "XSRF-TOKEN" for c in jar): call("GET", "/auth/me")
status, text = call(*sys.argv[2:])
jar.save(ignore_discard=True)
print(status, text)
P
web() { docker exec -e UI=http://$N-ui:8080 $N-web python /tmp/c.py "/tmp/$1" "${@:2}"; }
status() { web "$@" | cut -d' ' -f1; }
login() { printf '{"email":"%s","password":"%s"}' "$ADMIN_EMAIL" "$1"; }
change() { printf '{"currentPassword":"%s","newPassword":"%s"}' "$temporary" "$new"; }
recover() { infra/recover-administrator.sh "$1" <<<"$2" 2>&1; }

realbefore=$(users "$real")
check "An administrator is signed in" "$(status old POST /auth/login "$(login "$ADMIN_PASSWORD")")" 200
before=$(users $DB)
check "A mistyped confirmation stops it" "$(recover "$ADMIN_EMAIL" other@releaseguard.example | tail -1)" "Not the same. Nothing was changed."
check "An unknown account is refused" "$(recover nobody@releaseguard.example nobody@releaseguard.example | tail -1)" "refused: This is not an active administrator. Nothing was changed."
check "Neither changed an account" "$(users $DB)" "$before"
check "No web address does this" "$(status old POST /auth/recover "$(login x)") $(status old POST /auth/recover-administrator "$(login x)")" "404 404"

out=$(recover "$ADMIN_EMAIL" "$ADMIN_EMAIL")
temporary=$(sed -n 's/^.*temporary password: //p' <<<"$out")
check "The command gives a 20-character temporary password" "${#temporary}" 20
check "The session that was open has ended" "$(status old GET /auth/me)" 401
check "The old password no longer works" "$(status a POST /auth/login "$(login "$ADMIN_PASSWORD")")" 401
check "The command signed nobody in" "$(status b GET /auth/me)" 401
check "The temporary password works at the normal sign-in" "$(web c POST /auth/login "$(login "$temporary")" | grep -o '"mustChangePassword":true')" '"mustChangePassword":true'
check "but opens nothing until it is replaced" "$(status c GET /projects) $(status c GET /audit-events) $(status c GET /settings/workspace)" "403 403 403"
new=$(openssl rand -hex 12)
check "A new password is chosen" "$(status c POST /auth/password "$(change)")" 200
check "The temporary password is now useless" "$(status d POST /auth/login "$(login "$temporary")")" 401
check "The administrator works again" "$(status c GET /projects)" 200
check "The audit trail names the server operator, then the administrator" "$(web c GET /audit-events | cut -d' ' -f2- | python3 -I -c 'import json,sys; print("; ".join(e["action"]+" by "+e["actor"] for e in reversed(json.load(sys.stdin)["items"])))')" "SIGNED_IN by Administrator; ADMINISTRATOR_RECOVERED by Server operator; SIGNED_IN by Administrator; PASSWORD_CHANGED by Administrator"
check "The operator account is disabled and in no workspace" "$(sql $DB "select status, (select count(*) from workspace_memberships m where m.user_id=u.id) from users u where display_name='Server operator'")" "DISABLED|0"
check "The temporary password is in no log, and the command's container is gone" "$(docker logs $N-core 2>&1 | grep -c "$temporary" || true) $(docker ps -aq --filter label=com.docker.compose.oneoff=True --filter label=com.docker.compose.service=core-service | wc -l | xargs)" "0 0"
check "nor anywhere in the database" "$(docker exec $PG pg_dump -U "$POSTGRES_USER" $DB | grep -c "$temporary" || true)" 0
check "Your own accounts are untouched" "$(users "$real")" "$realbefore"
echo; echo "$checks checks, $failures failed"
[[ $failures == 0 ]]
