REAL_DB=$POSTGRES_DB; DB=${N//-/_}; RDB=$((5 + ${#N} % 10)); PG=releaseguard-postgres-1
export ADMIN_EMAIL=admin@releaseguard.example ADMIN_PASSWORD; ADMIN_PASSWORD=$(openssl rand -hex 16)
clean() {
  docker stop -t 15 $N-core >/dev/null 2>&1 || true
  for w in $(docker exec $PG psql -U "$POSTGRES_USER" -d $DB -Atc "SELECT id FROM workspaces" 2>/dev/null); do
    [[ $w =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ && $(docker exec $PG psql -U "$POSTGRES_USER" -d "$REAL_DB" -Atc "SELECT count(*) FROM workspaces WHERE id = '$w'") == 0 ]] || continue
    docker exec releaseguard-seaweedfs-1 sh -c 'echo "fs.rm -rf $0" | weed shell -master=127.0.0.1:9333 -filer=127.0.0.1:8888' "/buckets/${S3_BUCKET:-releaseguard-artifacts}/$w" >/dev/null 2>&1 || true
  done
  docker ps -aq --filter "name=^$N-" | xargs docker rm -f >/dev/null 2>&1 || true
  docker network rm $N >/dev/null 2>&1 || true
  docker exec releaseguard-redis-1 sh -c 'REDISCLI_AUTH=$1 redis-cli -n $2 flushdb' _ "$REDIS_PASSWORD" $RDB >/dev/null 2>&1 || true
  docker exec releaseguard-kafka-1 bash -c '/opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:9092 --delete --group $0.worker-tasks --group $0.diagnostics --group $0.execution --group $0.classification' $N >/dev/null 2>&1 || true
  docker exec $PG dropdb -U "$POSTGRES_USER" --if-exists $DB 2>/dev/null || true
}
trap clean EXIT; clean
docker exec $PG createdb -U "$POSTGRES_USER" $DB
docker network create --internal $N >/dev/null
export POSTGRES_HOST=postgres POSTGRES_DB=$DB REDIS_HOST=redis KAFKA_BOOTSTRAP_SERVERS=kafka:9092 SPRING_PROFILES_ACTIVE=local \
  SPRING_DATA_REDIS_DATABASE=$RDB CONSUMER_GROUP=$N SESSION_COOKIE_SECURE=false ALLOWED_TARGETS=http://buggyshop:3001 TRUSTED_PROXIES=$N-ui
start_core() {
  docker create --name $N-core --network releaseguard_data --memory 1g --read-only --tmpfs /tmp \
    -e POSTGRES_HOST -e POSTGRES_DB -e POSTGRES_USER -e POSTGRES_PASSWORD -e REDIS_HOST -e REDIS_PASSWORD -e KAFKA_BOOTSTRAP_SERVERS \
    -e SPRING_PROFILES_ACTIVE -e SPRING_DATA_REDIS_DATABASE -e CONSUMER_GROUP -e SESSION_COOKIE_SECURE \
    -e ALLOWED_TARGETS -e TRUSTED_PROXIES -e ADMIN_EMAIL -e ADMIN_PASSWORD -e SIGNING_KEY_FILE=/signing/core-signing-key.pem \
    -e S3_ENDPOINT=http://s3-gateway:8333 -e S3_BUCKET -e S3_CORE_ACCESS_KEY -e S3_CORE_SECRET_KEY \
    -v releaseguard_signing-private:/signing:ro "$@" releaseguard/core-service:0.1.0 >/dev/null
  docker network connect --alias core-service $N $N-core
  docker start $N-core >/dev/null
}
start_core
docker run -d --name $N-ui --network $N --read-only --tmpfs /tmp "$(docker inspect -f '{{.Config.Image}}' releaseguard-releaseguard-ui-1)" >/dev/null
for i in {1..90}; do docker exec $N-ui wget -q -O /dev/null http://127.0.0.1:8080/health/core 2>/dev/null && break; sleep 0.5; done
