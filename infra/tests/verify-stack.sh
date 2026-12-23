#!/usr/bin/env bash
set -uo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
P=releaseguard; CORE=http://127.0.0.1:${CORE_PORT:-8080}; UI=http://127.0.0.1:${UI_PORT:-3000}
failures=0; checks=0
check() { [[ $# == 3 ]] || { echo "FAIL  broken check: $1"; failures=$((failures + 1)); return; }; checks=$((checks + 1)); if [[ $2 == "$3" ]]; then echo "PASS  $1 ($2)"; else echo "FAIL  $1: got '$2', expected '$3'"; failures=$((failures + 1)); fi; }
code() { curl -s -o /dev/null -m 10 -w '%{http_code}' "$@"; }
until_is() {
  local end=$((SECONDS + $1)) want=$2 got; shift 2
  while got=$("$@" 2>/dev/null); [[ $got != "$want" && $SECONDS -lt $end ]]; do sleep 1; done; echo "$got"
}
kafka() { docker exec -i -e KAFKA_HEAP_OPTS=-Xmx128m $P-kafka-1 "/opt/kafka/bin/$1" --bootstrap-server localhost:9092 "${@:2}"; }
sql() { docker exec $P-postgres-1 psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Atc "$1"; }
worker_ready() { docker exec $P-browser-worker-1 bash -c "exec 3<>/dev/tcp/127.0.0.1/8081; printf 'GET /actuator/health/readiness HTTP/1.0\r\n\r\n' >&3; head -1 <&3 | cut -d' ' -f2" | tr -d '\r'; }
qa_ready() { docker exec $P-qa-intelligence-1 python -c "
import urllib.request as u, urllib.error as e
try: print(u.urlopen('http://127.0.0.1:8000/health/ready', timeout=8).status)
except e.HTTPError as x: print(x.code)"; }

echo "== Health and access"
for s in postgres redis kafka seaweedfs s3-gateway core-service browser-worker qa-intelligence releaseguard-ui; do
  check "$s is healthy" "$(docker inspect -f '{{.State.Health.Status}}' $P-$s-1)" healthy
done
check "Core readiness" "$(until_is 45 200 code $CORE/actuator/health/readiness)" 200
check "UI page" "$(code $UI/projects)" 200
check "UI reaches Core" "$(code $UI/health/core)" 200
check "Business path refused without sign-in" "$(code $CORE/api/v1/projects)" 401
check "Metrics are not public" "$(code $CORE/actuator/prometheus)" 401

echo "== Database"
check "Tables" "$(sql "select string_agg(tablename, ',' order by tablename) from pg_tables where schemaname='public'")" acceptance_criteria,ai_calls,artifacts,audit_events,bug_evidence,bug_notes,bug_reports,bug_status_history,discovered_elements,discovery_journeys,discovery_pages,discovery_snapshots,environment_versions,environments,failure_classifications,fix_verifications,flyway_schema_history,generation_jobs,investigation_requests,investigations,outbox_events,processed_events,projects,regression_runs,requirement_versions,requirements,test_case_attempts,test_case_criteria,test_case_versions,test_cases,test_run_cases,test_runs,test_step_results,test_steps,users,worker_tasks,workspace_memberships,workspaces
check "Migrations applied, all successful" "$(sql 'select count(*)||chr(47)||count(*) filter (where success) from flyway_schema_history')" 8/8

check "Passwords are stored as Argon2id only" "$(sql "select count(*) from users where password_hash not like '\$argon2id\$%'")" 0

echo "== Sign-in, through the UI address"
jar=$(mktemp); trap 'rm -f "$jar"' EXIT
read -r email password ws user < <(python3 infra/tests/check_account.py open)
trap 'rm -f "$jar"; python3 infra/tests/check_account.py close "$ws"' EXIT
call() {
  curl -s -m 10 -b "$jar" -c "$jar" -X "$1" -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $(awk '$6=="XSRF-TOKEN"{print $7}' "$jar")" \
    ${3:+--data-binary @-} -w '\n%{http_code}' "$UI/api/v1$2" <<<"${3:-}" | python3 -I -c '
import json, sys
*body, status = sys.stdin.read().split("\n")
try: code = json.loads("".join(body)).get("code", "")
except Exception: code = ""
print((status + " " + code).strip())'
}
call GET /auth/me >/dev/null
wrong=$(printf '{"email":"nobody-%s@releaseguard.example","password":"wrong"}' $RANDOM)
check "Wrong password" "$(call POST /auth/login "$wrong")" "401 INVALID_CREDENTIALS"
login=$(E="$email" W="$password" python3 -I -c 'import json, os; print(json.dumps({"email": os.environ["E"], "password": os.environ["W"]}))')
check "An administrator signs in" "$(call POST /auth/login "$login")" 200
check "The sign-in is in the audit trail" "$(sql "select action from audit_events where workspace_id='$ws' order by created_at desc limit 1")" SIGNED_IN
check "Session cookie is hidden from scripts" "$(grep -c '^#HttpOnly_.*RG_SESSION' "$jar")" 1
check "Projects open" "$(call GET /projects)" 200
project='{"projectKey":"CHECK","name":"Must not be saved","initialEnvironment":{"name":"QA","baseUrl":"http://postgres:5432","allowedRoutePrefixes":["/"]}}'
check "Internal address refused as a target" "$(call POST /projects "$project")" "400 VALIDATION_FAILED"
check "Change without the CSRF token refused" "$(curl -s -m 10 -b "$jar" -X POST -H 'Content-Type: application/json' -d "$project" "$UI/api/v1/projects" | grep -o CSRF_TOKEN_INVALID)" CSRF_TOKEN_INVALID
check "Session survives a Core restart" "$(docker restart $P-core-service-1 >/dev/null; until_is 60 200 code $CORE/actuator/health/readiness >/dev/null; call GET /auth/me)" 200
check "Sign out" "$(call POST /auth/logout)" 204
check "Session is gone" "$(call GET /auth/me)" "401 UNAUTHORIZED"

echo "== Events"
cid=$(uuidgen | tr A-F a-f)
ping=$(curl -s -m 10 -X POST -H "X-Correlation-ID: $cid" $CORE/internal/diagnostics/pings | sed -E 's/.*"pingId":"([^"]+)".*/\1/')
replies() { curl -s -m 5 "$CORE/internal/diagnostics/pings/$ping" | grep -oE 'browser-worker|qa-intelligence' | sort | paste -sd, -; }
check "Both services answered the ping" "$(until_is 20 browser-worker,qa-intelligence replies)" browser-worker,qa-intelligence
for s in core-service browser-worker qa-intelligence; do
  check "$s logged the same correlation ID" "$(docker logs $P-$s-1 2>&1 | grep -cF "[$cid]" | sed 's/^[1-9][0-9]*$/yes/')" yes
done
key=$(uuidgen)
echo "$key|{\"not\":\"an event\"}" | kafka kafka-console-producer.sh --topic rg.diagnostic.ping.requested.v1 --reader-property parse.key=true --reader-property 'key.separator=|' >/dev/null 2>&1
dead=$(kafka kafka-console-consumer.sh --topic rg.dlq.diagnostic.ping.requested.v1 --from-beginning --timeout-ms 9000 --formatter-property print.key=true --formatter-property print.headers=true 2>/dev/null | grep -aF "$key")
check "Malformed event dead-lettered once by each service" "$(grep -ac . <<<"$dead")" 2
check "by the Worker" "$(grep -c 'rg.browser-worker.diagnostics' <<<"$dead")" 1
check "by QA Intelligence" "$(grep -c 'rg.qa-intelligence.diagnostics' <<<"$dead")" 1
check "with the same error code header" "$(grep -c 'rg-error-code:CONTRACT_VIOLATION' <<<"$dead")" 2
check "DLQ record keeps the original body" "$(grep -c '{"not":"an event"}' <<<"$dead")" 2
check "Broker topics match topics.json" "$(./infra/compose.sh --profile infra run --rm --no-deps kafka-setup 2>/dev/null | tail -1)" "22 topics match topics.json"
check "Unknown topics are not auto-created" "$(echo x | kafka kafka-console-producer.sh --topic rg.typo.test.created.v1 --command-property max.block.ms=3000 >/dev/null 2>&1; kafka kafka-topics.sh --list | grep -c typo)" 0

echo "== Kafka outage and recovery"
docker stop -t 20 $P-kafka-1 >/dev/null
check "Core not ready" "$(until_is 25 503 code $CORE/actuator/health/readiness)" 503
check "Core still alive" "$(code $CORE/actuator/health/liveness)" 200
check "Worker not ready" "$(until_is 25 503 worker_ready)" 503
check "QA Intelligence not ready" "$(until_is 25 503 qa_ready)" 503
docker start $P-kafka-1 >/dev/null
check "Core recovered" "$(until_is 60 200 code $CORE/actuator/health/readiness)" 200
check "Worker recovered" "$(until_is 60 200 worker_ready)" 200
check "QA Intelligence recovered" "$(until_is 60 200 qa_ready)" 200
ping=$(curl -s -m 10 -X POST $CORE/internal/diagnostics/pings | sed -E 's/.*"pingId":"([^"]+)".*/\1/')
check "Events flow again" "$(until_is 45 browser-worker,qa-intelligence replies)" browser-worker,qa-intelligence

echo "== Redis comes back on a new address"
redis_ip() { docker inspect -f "{{(index .NetworkSettings.Networks \"${P}_data\").IPAddress}}" $P-redis-1; }
old=$(redis_ip)
call POST /auth/login "$login" >/dev/null
docker stop -t 10 $P-redis-1 >/dev/null
check "Meanwhile signed-in users get a clear error" "$(call GET /auth/me)" "503 DEPENDENCY_UNAVAILABLE"
holders=()
for i in {1..20}; do
  holders+=($P-address-holder-$i)
  docker run -d --rm --name $P-address-holder-$i --network ${P}_data nginx:stable-alpine >/dev/null
  [[ $(docker inspect -f "{{(index .NetworkSettings.Networks \"${P}_data\").IPAddress}}" $P-address-holder-$i) == "$old" ]] && break
done
docker start $P-redis-1 >/dev/null
check "Redis really moved" "$([[ -n $(redis_ip) && $(redis_ip) != "$old" ]] && echo yes || echo no)" yes
check "Core follows it within 75 s" "$(sleep 12; until_is 63 200 code $CORE/actuator/health/readiness)" 200
docker rm -f "${holders[@]}" >/dev/null

echo "== PostgreSQL outage"
call POST /auth/login "$login" >/dev/null
docker stop -t 20 $P-postgres-1 >/dev/null
check "Users get a clear error" "$(call GET /projects)" "503 DEPENDENCY_UNAVAILABLE"
docker start $P-postgres-1 >/dev/null
check "Core recovers without a restart" "$(until_is 60 200 code $CORE/actuator/health/readiness)" 200
check "The session is still valid" "$(call GET /projects)" 200
call POST /auth/logout >/dev/null

echo; echo "$checks checks, $failures failed"
[[ $failures == 0 ]]
