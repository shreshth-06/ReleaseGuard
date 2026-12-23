#!/usr/bin/env bash
# Shreshth :: REPLACES the current database and evidence. The current state is first saved to backups/.
set -euo pipefail
cd "$(dirname "$0")/.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
P=${COMPOSE_PROJECT_NAME:-releaseguard}
from=${1:?Give the folder of a backup}
setting() { sed -n "s/^$1=//p" .env | tail -n 1; }
user=$(setting POSTGRES_USER); db=$(setting POSTGRES_DB)
(cd "$from" && shasum -s -a 256 -c SHA256) || { echo "This backup is damaged or incomplete. Nothing was changed." >&2; exit 1; }
echo "The backup holds: $(paste -sd, - < "$from/about.txt"). It replaces what is there now."
read -rp "Type restore to continue: " typed
[[ $typed == restore ]] || { echo "Nothing was changed." >&2; exit 2; }
infra/backup.sh "backups/before-restore-$(date +%Y%m%d-%H%M%S)"
infra/compose.sh --profile app stop core-service browser-worker qa-intelligence releaseguard-ui s3-gateway >/dev/null 2>&1
pg() { docker exec -i -e PGOPTIONS="-c client_min_messages=warning" $P-postgres-1 "$@"; }
pg dropdb -U "$user" --if-exists "${db}_incoming"
pg createdb -U "$user" "${db}_incoming"
pg pg_restore -U "$user" -d "${db}_incoming" --exit-on-error < "$from/database.dump"
pg dropdb -U "$user" --force "$db"
pg psql -U "$user" -d postgres -qc "ALTER DATABASE \"${db}_incoming\" RENAME TO \"$db\""
docker stop -t 45 $P-seaweedfs-1 >/dev/null
docker run --rm -i --network none -v ${P}_seaweedfs-data:/data --entrypoint sh "$(docker inspect -f '{{.Config.Image}}' $P-seaweedfs-1)" -c 'find /data -mindepth 1 -delete && tar -C /data -xzf -' < "$from/evidence.tar.gz"
docker restart $P-redis-1 >/dev/null
infra/compose.sh --profile app up -d --no-build --wait >/dev/null 2>&1 || { echo "The data is back, but a service did not start: infra/compose.sh --profile app ps" >&2; exit 1; }
echo "Restored. Everybody signs in again."
