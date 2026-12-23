#!/usr/bin/env bash
# Shreshth :: A backup holds private data but not .env. Keep a copy of .env somewhere safe.
set -euo pipefail
cd "$(dirname "$0")/.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
P=${COMPOSE_PROJECT_NAME:-releaseguard}
setting() { sed -n "s/^$1=//p" .env | tail -n 1; }
user=$(setting POSTGRES_USER); db=$(setting POSTGRES_DB)
sql() { docker exec $P-postgres-1 psql -U "$user" -d "$db" -v ON_ERROR_STOP=1 -Atc "$1"; }
open=$(sql "SELECT count(*) FROM test_runs WHERE status IN ('QUEUED', 'RUNNING')")
[[ $open == 0 ]] || { echo "$open test runs are not over. Wait for them or cancel them first." >&2; exit 1; }
umask 077
to=${1:-backups/$(date +%Y%m%d-%H%M%S)}
[[ ! -e $to ]] || { echo "$to exists already." >&2; exit 1; }
mkdir -p "$to"; trap 'echo "The backup in $to is not complete." >&2' EXIT
docker exec $P-postgres-1 pg_dump -U "$user" -Fc "$db" > "$to/database.dump"
docker stop -t 45 $P-seaweedfs-1 >/dev/null
status=0
docker run --rm --network none -v ${P}_seaweedfs-data:/data:ro --entrypoint tar "$(docker inspect -f '{{.Config.Image}}' $P-seaweedfs-1)" -C /data -czf - . > "$to/evidence.tar.gz" || status=$?
docker start $P-seaweedfs-1 >/dev/null
[[ $status == 0 ]]
sql "SELECT 'migrations ' || count(*) FROM flyway_schema_history UNION ALL SELECT 'runs ' || count(*) FROM test_runs UNION ALL SELECT 'evidence files ' || count(*) FROM artifacts WHERE state = 'STORED'" > "$to/about.txt"
(cd "$to" && shasum -a 256 database.dump evidence.tar.gz about.txt > SHA256)
for i in {1..60}; do [[ $(docker inspect -f '{{.State.Health.Status}}' $P-seaweedfs-1 $P-s3-gateway-1 | sort -u) == healthy ]] && break; sleep 1; done
trap - EXIT
echo "Saved $(du -sh "$to" | cut -f1 | tr -d ' ') in $to: $(paste -sd, - < "$to/about.txt")"
