#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
P=rg-evidence-check; W=aaaaaaaa-0000-4000-8000-000000000001; bucket=check-artifacts
clean() { docker rm -f $P-postgres-1 $P-seaweedfs-1 >/dev/null 2>&1 || true; rm -rf "$work"; }
work=$(mktemp -d); trap clean EXIT
docker rm -f $P-postgres-1 $P-seaweedfs-1 >/dev/null 2>&1 || true
image() { docker inspect -f '{{.Config.Image}}' releaseguard-$1-1; }
docker run -d --name $P-postgres-1 --network none -e POSTGRES_HOST_AUTH_METHOD=trust -e POSTGRES_USER=check -e POSTGRES_DB=check -v "$PWD/services/core-service/src/main/resources/db/migration:/sql:ro" "$(image postgres)" >/dev/null
docker run -d --name $P-seaweedfs-1 --network none --entrypoint sh -e S3_BUCKET=$bucket -e S3_CORE_ACCESS_KEY=a -e S3_CORE_SECRET_KEY=b -e S3_WORKER_ACCESS_KEY=c -e S3_WORKER_SECRET_KEY=d \
  -v "$PWD/infra/seaweedfs/start.sh:/setup/start.sh:ro" "$(image seaweedfs)" /setup/start.sh >/dev/null
sql() { docker exec -i $P-postgres-1 psql -h 127.0.0.1 -U check -d check -v ON_ERROR_STOP=1 -Atq "$@"; }
for i in {1..60}; do sql -c 'select 1' >/dev/null 2>&1 && docker exec $P-seaweedfs-1 wget -q -O /dev/null http://127.0.0.1:8888/ 2>/dev/null && break; sleep 0.5; done
for f in $(ls services/core-service/src/main/resources/db/migration | sort -V); do sql -f "/sql/$f" >/dev/null; done
checks=0; failures=0
check() { checks=$((checks + 1)); if [[ $2 == *"$3"* ]]; then echo "PASS  $1"; else echo "FAIL  $1: got '$2', expected '$3'"; failures=$((failures + 1)); fi; }

sql >/dev/null <<'S'
-- Only the columns that the report reads. Everything else may be missing.
SET session_replication_role = replica;
DO $$ DECLARE c record; t text; BEGIN
  FOREACH t IN ARRAY ARRAY['artifacts','test_runs','bug_reports','investigations','test_run_cases','regression_runs','audit_events'] LOOP
    FOR c IN SELECT column_name FROM information_schema.columns WHERE table_schema='public' AND table_name=t AND is_nullable='NO'
      AND column_name NOT IN (SELECT a.attname FROM pg_index i JOIN pg_attribute a ON a.attrelid=i.indrelid AND a.attnum=ANY(i.indkey) WHERE i.indrelid=t::regclass AND i.indisprimary) LOOP
      EXECUTE format('ALTER TABLE %I ALTER COLUMN %I DROP NOT NULL', t, c.column_name);
    END LOOP;
    FOR c IN SELECT conname FROM pg_constraint WHERE conrelid=t::regclass AND contype='c' LOOP EXECUTE format('ALTER TABLE %I DROP CONSTRAINT %I', t, c.conname); END LOOP;
  END LOOP;
END $$;
INSERT INTO test_runs (id, completed_at) SELECT ('00000000-0000-4000-8000-00000000000'||n)::uuid, CASE WHEN n <> 7 THEN now() - interval '100 days' END FROM generate_series(1, 7) n;
-- 1 old, 2 young, 3 with a bug, 4 investigated, 5 regression, 6 named in the audit trail, 7 not over
INSERT INTO artifacts (id, test_run_id, object_key, state, created_at)
  SELECT ('11111111-0000-4000-8000-00000000000'||n)::uuid, ('00000000-0000-4000-8000-00000000000'||n)::uuid, 'aaaaaaaa-0000-4000-8000-000000000001/run'||n||'/a b.png', 'STORED', now() - CASE WHEN n = 2 THEN interval '1 day' ELSE interval '100 days' END FROM generate_series(1, 7) n;
INSERT INTO bug_reports (id, test_run_id) VALUES (gen_random_uuid(), '00000000-0000-4000-8000-000000000003');
INSERT INTO test_run_cases (id, test_run_id) VALUES ('22222222-0000-4000-8000-000000000004', '00000000-0000-4000-8000-000000000004');
INSERT INTO investigations (id, test_run_case_id) VALUES (gen_random_uuid(), '22222222-0000-4000-8000-000000000004');
INSERT INTO regression_runs (test_run_id) VALUES ('00000000-0000-4000-8000-000000000005');
INSERT INTO audit_events (id, entity_id) VALUES (gen_random_uuid(), '11111111-0000-4000-8000-000000000006');
S
put() { docker exec $P-seaweedfs-1 sh -c 'echo evidence > /tmp/f && curl -sf -F "file=@/tmp/f" "http://127.0.0.1:8888/buckets/$0" >/dev/null 2>&1' "$bucket/$1" || { echo "Could not store $1" >&2; exit 1; }; }
for n in 1 2 3 4 5 6 7; do put "$W/run$n/a%20b.png"; done
put "$W/stray.png"
tool() { COMPOSE_PROJECT_NAME=$P POSTGRES_USER=check POSTGRES_DB=check S3_BUCKET=$bucket EVIDENCE_BACKUPS=$work GRACE_HOURS=${GRACE_HOURS:-24} ARTIFACT_RETENTION_DAYS=$1 infra/evidence-storage.sh ${2:-} 2>&1; }

check "By default everything is kept for ever" "$(tool 0)" "REPORT 0 files"
report=$(tool 30)
check "With 30 days exactly one file is out of date" "$report" "REPORT 1 files would be deleted. Nothing was changed."
for reason in "a bug refers to its run" "an investigation refers to its run" "a regression run" "the audit trail names it" "its run is not over" "younger than the retention time" "NEW: not in the database yet"; do check "Kept: $reason" "$report" "$reason"; done
check "A wrong number deletes nothing" "$(tool 30 delete <<<7)" "Nothing was deleted."
check "Still the same" "$(tool 30)" "REPORT 1 files"
check "The right number deletes it" "$(tool 30 delete <<<1)" "DELETED 1 files"
after=$(tool 30)
check "Then nothing is left to delete" "$after" "REPORT 0 files"
check "The database still has its record" "$(sql -c 'select count(*) from artifacts')" 7
check "and the report says that the file is gone" "$after" "1 files that the database names are not in the store"
check "A file that nobody knows goes after a day" "$(GRACE_HOURS=0 tool 0)" "REPORT 1 files"
check "The list of deleted files is kept" "$(cat "$work"/deleted-evidence-*)" "deleted $W/run1/a b.png"
sql -c 'set session_replication_role = replica; delete from artifacts' >/dev/null
check "An empty database never empties the store" "$(GRACE_HOURS=0 tool 0 || true)" "Refused"
check "A word instead of a number is refused" "$(tool soon || true)" "must be a whole number"
echo; echo "$checks checks, $failures failed"
[[ $failures == 0 ]]
