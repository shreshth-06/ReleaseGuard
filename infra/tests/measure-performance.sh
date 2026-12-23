#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
unset OPENAI_API_KEY LLM_PROVIDER
out=${1:-$(mktemp -d)}; mkdir -p "$out"; out=$(cd "$out" && pwd); chmod 777 "$out"
N=rg-performance; . infra/tests/temporary-stack.sh
part() { docker run --rm -i --network $N -e ADMIN_EMAIL -e ADMIN_PASSWORD -e BASE=http://core-service:8080 -e PART="$1" -v "$PWD/infra/tests/measure-performance.mjs:/m.mjs:ro" -v "$out:/out" mcr.microsoft.com/playwright:v1.66.1-noble node /m.mjs; }
sql() { docker exec -i $PG psql -U "$POSTGRES_USER" -d $DB -v ON_ERROR_STOP=1 -qAt "$@"; }
echo "== Work in the browser"; part prepare
spread="round(percentile_cont(0.5) WITHIN GROUP (ORDER BY x)) || ' ms, slowest ' || round(max(x)) || ' ms, of ' || count(*)"
echo "Event saved until Kafka has it: $(sql -c "SELECT $spread FROM (SELECT extract(epoch FROM published_at - created_at) * 1000 x FROM outbox_events WHERE published_at IS NOT NULL) e")"
echo "Run queued until its browser starts: $(sql -c "SELECT $spread FROM (SELECT extract(epoch FROM started_at - queued_at) * 1000 x FROM test_runs) e")"
echo "Classification, asked until stored: $(sql -c "SELECT $spread FROM (SELECT extract(epoch FROM completed_at - requested_at) * 1000 x FROM failure_classifications WHERE status = 'COMPLETED') e")"
sql < infra/tests/performance-data.sql >/dev/null
echo "== Data: $(sql -c "SELECT (SELECT count(*) FROM projects) || ' projects, ' || (SELECT count(*) FROM requirements) || ' requirements, ' || (SELECT count(*) FROM test_cases) || ' tests, ' || (SELECT count(*) FROM test_runs) || ' runs, ' || (SELECT count(*) FROM test_run_cases) || ' results, ' || (SELECT count(*) FROM test_step_results) || ' step results, ' || (SELECT count(*) FROM bug_reports) || ' bugs; ' || pg_size_pretty(pg_database_size(current_database()))")"
status=0; part measure || status=1
echo "== Core: $(docker stats --no-stream --format '{{.MemUsage}}' $N-core)"
exit $status
