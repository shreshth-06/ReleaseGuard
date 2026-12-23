#!/usr/bin/env bash
# Shreshth :: A report by default. With "delete" it removes files after asking for their number.
set -euo pipefail
cd "$(dirname "$0")/.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
P=${COMPOSE_PROJECT_NAME:-releaseguard}
setting() { echo "${!1-$(sed -n "s/^$1=//p" .env | tail -n 1)}"; }
days=$(setting ARTIFACT_RETENTION_DAYS); days=${days:-0}
[[ $days =~ ^[0-9]+$ ]] || { echo "ARTIFACT_RETENTION_DAYS must be a whole number." >&2; exit 1; }
bucket=$(setting S3_BUCKET); bucket=${bucket:-releaseguard-artifacts}
user=$(setting POSTGRES_USER); db=$(setting POSTGRES_DB)
records() {
  docker exec $P-postgres-1 psql -U "$user" -d "$db" -v ON_ERROR_STOP=1 -AtF $'\t' -c "SELECT a.object_key, CASE
    WHEN $days = 0 OR a.created_at > now() - interval '1 day' * $days THEN 'KEPT: younger than the retention time'
    WHEN r.completed_at IS NULL THEN 'KEPT: its run is not over'
    WHEN EXISTS (SELECT 1 FROM bug_reports b WHERE b.test_run_id = r.id) OR EXISTS (SELECT 1 FROM bug_evidence e WHERE e.artifact_id = a.id) THEN 'KEPT: a bug refers to its run'
    WHEN EXISTS (SELECT 1 FROM investigations i JOIN test_run_cases c ON c.id = i.test_run_case_id WHERE c.test_run_id = r.id) THEN 'KEPT: an investigation refers to its run'
    WHEN EXISTS (SELECT 1 FROM regression_runs g WHERE g.test_run_id = r.id) THEN 'KEPT: a regression run'
    WHEN EXISTS (SELECT 1 FROM audit_events u WHERE u.entity_id = a.id OR strpos(coalesce(u.before_value, '{}')::text || coalesce(u.after_value, '{}')::text, a.id::text) > 0) THEN 'KEPT: the audit trail names it'
    ELSE 'EXPIRED: older than $days days' END
    FROM artifacts a JOIN test_runs r ON r.id = a.test_run_id WHERE a.state = 'STORED'"
}
compare() {
  records > "$list"
  docker run --rm -i --network container:$P-seaweedfs-1 --read-only -v "$PWD/infra/evidence-storage.py:/s.py:ro" releaseguard/qa-intelligence:0.1.0 python -I /s.py "$bucket" "$1" "$2" "${GRACE_HOURS:-24}" < "$list"
}
list=$(mktemp); trap 'rm -f "$list"' EXIT
report=$(compare report 0); echo "$report"
[[ ${1:-} == delete ]] || exit 0
count=$(sed -n 's/^REPORT \([0-9]*\) .*/\1/p' <<<"$report")
[[ $count != 0 ]] || exit 0
echo "These $count files cannot be brought back without a backup (infra/backup.sh)."
read -rp "Type $count to delete them: " typed
[[ $typed == "$count" ]] || { echo "Nothing was deleted." >&2; exit 2; }
folder=${EVIDENCE_BACKUPS:-backups}; mkdir -p "$folder"; chmod 700 "$folder"
log=$folder/deleted-evidence-$(date +%Y%m%d-%H%M%S).txt
compare delete "$count" | tee "$log" | tail -1
docker exec $P-seaweedfs-1 sh -c 'printf "lock\nvolume.vacuum -garbageThreshold 0.01\nunlock\n" | weed shell -master=127.0.0.1:9333 -filer=127.0.0.1:8888' >/dev/null 2>&1 || echo "The space is given back later."
echo "The list is in $log"
