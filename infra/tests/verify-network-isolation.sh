#!/usr/bin/env bash
set -uo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
export NETTEST=1
P=releaseguard
WORKER=$P-browser-worker-1
IMG=nginx:stable-alpine
failures=0; checks=0

result() {
  checks=$((checks + 1))
  if [[ $1 == ok ]]; then printf 'PASS  %s\n' "$2"; else printf 'FAIL  %s\n' "$2"; failures=$((failures + 1)); fi
}
ip_of() { docker inspect -f "{{with index .NetworkSettings.Networks \"${P}_$2\"}}{{.IPAddress}}{{end}}" "$P-$1-1"; }

probe() {
  docker run --rm -i --network "$1" $IMG sh -c '
    while read -r h p _; do (if nc -z -w 4 "$h" "$p" >/dev/null 2>&1; then r=open; else r=closed; fi; echo "$h $p $r") & done; wait'
}
expect() {
  local host port note state
  while read -r host port note; do
    state=$(awk -v h="$host" -v p="$port" '$1==h && $2==p {print $3}' <<<"$3")
    if [[ $state == "$1" ]]; then result ok "$2: $host:$port $1 ($note)"; else result bad "$2: $host:$port expected $1, was ${state:-unknown} ($note)"; fi
  done
}

cleanup() {
  ./infra/compose.sh --profile nettest rm -sf approved-target-stub unapproved-target-stub >/dev/null 2>&1
  docker network rm ${P}_unapproved >/dev/null 2>&1
  echo "s3.bucket.delete -name isolation-other" | docker exec -i $P-seaweedfs-1 weed shell -master=127.0.0.1:9333 -filer=127.0.0.1:8888 >/dev/null 2>&1
  echo "fs.rm -rf /buckets/$S3_BUCKET/isolation-test" | docker exec -i $P-seaweedfs-1 weed shell -master=127.0.0.1:9333 -filer=127.0.0.1:8888 >/dev/null 2>&1
}
trap cleanup EXIT

[[ $(docker inspect -f '{{.State.Health.Status}}' $WORKER 2>/dev/null) == healthy ]] || { echo "Start the infra and app profiles first." >&2; exit 2; }
./infra/compose.sh --profile nettest up -d --no-deps approved-target-stub unapproved-target-stub >/dev/null 2>&1 || { echo "Could not start the stubs" >&2; exit 2; }
echo "s3.bucket.create -name isolation-other" | docker exec -i $P-seaweedfs-1 weed shell -master=127.0.0.1:9333 -filer=127.0.0.1:8888 >/dev/null 2>&1

echo "== Container settings (DEV_PORTS=${DEV_PORTS:-0})"
nets=$(docker inspect -f '{{range $k, $v := .NetworkSettings.Networks}}{{$k}} {{end}}' $WORKER)
[[ $nets == "${P}_target ${P}_worker " ]] && result ok "Worker joins only worker and target" || result bad "Worker networks: $nets"
[[ -z $(docker port $WORKER) ]] && result ok "Worker publishes no port" || result bad "Worker publishes ports"
[[ $(docker exec $WORKER id -u) != 0 ]] && result ok "Worker is not root" || result bad "Worker runs as root"
mounts=$(docker inspect -f '{{json .Mounts}}' $WORKER)
grep -q docker.sock <<<"$mounts" && result bad "Docker socket is mounted" || result ok "No Docker socket"
routes=$(docker run --rm --network container:$WORKER $IMG sh -c 'ip route; ip -6 route 2>/dev/null')
grep -q '^default' <<<"$routes" && result bad "Worker has a default route" || result ok "Worker has no default route"
nets=$(docker inspect -f '{{range $k, $v := .NetworkSettings.Networks}}{{$k}} {{end}}' $P-seaweedfs-1)
[[ $nets == "${P}_storage " ]] && result ok "SeaweedFS joins only storage" || result bad "SeaweedFS networks: $nets"
members=$(docker network inspect -f '{{range .Containers}}{{.Name}} {{end}}' ${P}_storage | tr ' ' '\n' | sed '/^$/d' | sort | paste -sd' ' -)
[[ $members == "$P-s3-gateway-1 $P-seaweedfs-1" ]] && result ok "storage holds only SeaweedFS and its gateway" || result bad "storage members: $members"
[[ $(docker exec $P-s3-gateway-1 id -u) != 0 ]] && result ok "Gateway is not root" || result bad "Gateway runs as root"
listeners=$(docker run --rm --network container:$P-s3-gateway-1 $IMG netstat -lnt | awk '/LISTEN/ {print $4}' | grep -v '^127\.' | sort -u | paste -sd' ' -)
[[ $listeners == "0.0.0.0:8333" ]] && result ok "Gateway listens on 8333 and nothing else" || result bad "Gateway listeners: $listeners"

PG=$(ip_of postgres data); RD=$(ip_of redis data); CORE=$(ip_of core-service data); QA=$(ip_of qa-intelligence ml)
SW=$(ip_of seaweedfs storage); GWW=$(ip_of s3-gateway worker); GWD=$(ip_of s3-gateway data); GWS=$(ip_of s3-gateway storage)
UI=$(ip_of releaseguard-ui edge); BAD=$(ip_of unapproved-target-stub unapproved)
HOSTIP=$(docker run --rm --network ${P}_edge $IMG sh -c "getent ahostsv4 host.docker.internal | awk 'NR==1{print \$1}'")
[[ -n $PG && -n $RD && -n $CORE && -n $QA && -n $UI && -n $SW && -n $GWW && -n $GWD && -n $GWS && -n $BAD && -n $HOSTIP ]] || { echo "Could not read every address" >&2; exit 2; }

data_targets="postgres 5432 PostgreSQL by name
$PG 5432 PostgreSQL by IP
redis 6379 Redis by name
$RD 6379 Redis by IP
core-service 8080 Core by name
$CORE 8080 Core by IP"
ml_targets="qa-intelligence 8000 QA Intelligence by name
$QA 8000 QA Intelligence by IP"
edge_targets="releaseguard-ui 8080 UI by name
$UI 8080 UI by IP
1.1.1.1 443 internet by IP
example.com 443 internet by name
host.docker.internal ${UI_PORT:-3000} Docker host by name
$HOSTIP ${UI_PORT:-3000} Docker host by IP"
[[ ${DEV_PORTS:-0} == 1 ]] && edge_targets="$edge_targets
$HOSTIP ${POSTGRES_PORT:-5432} PostgreSQL through the development port"
stub_targets="unapproved-target-stub 80 unapproved target by name
$BAD 80 unapproved target by IP"
seaweed_ports="9333 master
19333 master gRPC
8888 filer
18888 filer gRPC
8080 volume
18080 volume gRPC
18333 S3 gRPC"
on() { awk -v h="$1" '{p=$1; $1=""; print h, p $0}'; }
allowed="kafka 9092 Kafka client port
s3-gateway 8333 S3 gateway by name
$GWW 8333 S3 gateway by IP
approved-target-stub 80 approved target"
storage_direct="seaweedfs 8333 SeaweedFS S3 port directly, by name
$(on "$SW" <<<"$seaweed_ports
8333 S3 port directly")
$(on "$GWS" <<<"8333 gateway address on storage")
$(on "$GWD" <<<"8333 gateway address on data")"
gateways=$(for n in worker target; do docker network inspect -f '{{range .IPAM.Config}}{{.Gateway}} {{end}}' ${P}_$n; done | tr ' ' '\n' | grep -E '^[0-9.]+$' | sed 's/$/ 80 network gateway/')
extra="169.254.169.254 80 cloud metadata address
2606:4700:4700::1111 443 internet over IPv6
kafka 9093 Kafka controller port
$gateways"
blocked="$data_targets
$ml_targets
$edge_targets
$stub_targets
$(on seaweedfs <<<"$seaweed_ports")
$storage_direct
$(on s3-gateway <<<"$seaweed_ports")
$(on "$GWW" <<<"$seaweed_ports")
$(sed '/^$/d' <<<"$extra")"

echo "== Positive controls: each service is up, seen from somewhere allowed to reach it"
expect open "control" "$(probe ${P}_data <<<"$data_targets")" <<<"$data_targets"
expect open "control" "$(probe ${P}_ml <<<"$ml_targets")" <<<"$ml_targets"
expect open "control" "$(probe ${P}_edge <<<"$edge_targets")" <<<"$edge_targets"
expect open "control" "$(probe ${P}_unapproved <<<"$stub_targets")" <<<"$stub_targets"
own=$(on 127.0.0.1 <<<"$seaweed_ports"); expect open "control inside SeaweedFS" "$(probe container:$P-seaweedfs-1 <<<"$own")" <<<"$own"
own="127.0.0.1 9093 Kafka controller port"; expect open "control inside Kafka" "$(probe container:$P-kafka-1 <<<"$own")" <<<"$own"

own="$SW 8333 S3 port
$SW 18333 S3 gRPC"; expect open "control from the gateway" "$(probe container:$P-s3-gateway-1 <<<"$own")" <<<"$own"
own="$(on "$SW" <<<"$(grep -v ^18333 <<<"$seaweed_ports")")"; expect closed "gateway itself cannot reach" "$(probe container:$P-s3-gateway-1 <<<"$own")" <<<"$own"
own="$GWD 8333 gateway address on data"; expect open "control from data" "$(probe ${P}_data <<<"$own")" <<<"$own"

echo "== From the Worker"
seen=$(probe container:$WORKER <<<"$allowed
$blocked")
expect open "Worker" "$seen" <<<"$allowed"
expect closed "Worker" "$seen" <<<"$blocked"
dns='nslookup -type=a example.com >/dev/null 2>&1 && echo resolved || echo refused'
[[ $(docker run --rm --network ${P}_edge $IMG sh -c "$dns") == resolved ]] && result ok "control: external DNS works on edge" || result bad "control: external DNS does not work on edge"
[[ $(docker run --rm --network container:$WORKER $IMG sh -c "$dns") == refused ]] && result ok "Worker: external DNS lookup refused" || result bad "Worker: external DNS lookup succeeded"

own="127.0.0.1 8081 Worker health port"; expect open "control inside the Worker" "$(probe container:$WORKER <<<"$own")" <<<"$own"
listeners=$(docker run --rm --network container:$WORKER $IMG netstat -lntu | awk '/^(tcp|udp)/ {print $4}' | grep -vE '^(127\.|::1:|::ffff:127\.)' | sort -u | paste -sd' ' -)
[[ -z $listeners ]] && result ok "Worker listens for no other container" || result bad "Worker listens on: $listeners"
worker_ports="browser-worker 8081 Worker health port by name
$(ip_of browser-worker target) 8081 Worker health port by target address
$(ip_of browser-worker worker) 8081 Worker health port by worker address"

echo "== From the target network, where approved targets live"
own="$storage_direct
$(on "$GWW" <<<"$seaweed_ports
8333 gateway address on worker")
$(on s3-gateway <<<"$seaweed_ports
8333 gateway by name")"
expect closed "Target" "$(probe ${P}_target <<<"$own")" <<<"$own"
expect closed "Target" "$(probe ${P}_target <<<"$worker_ports")" <<<"$worker_ports"
own="approved-target-stub 80 approved target"; expect open "control on target" "$(probe ${P}_target <<<"$own")" <<<"$own"

echo "== From QA Intelligence"
Q=$P-qa-intelligence-1
nets=$(docker inspect -f '{{range $k, $v := .NetworkSettings.Networks}}{{$k}} {{end}}' $Q)
[[ $nets == "${P}_ml " ]] && result ok "QA Intelligence joins only ml" || result bad "QA Intelligence networks: $nets"
[[ -z $(docker port $Q) ]] && result ok "QA Intelligence publishes no port" || result bad "QA Intelligence publishes ports"
own="kafka 9092 Kafka"; expect open "QA Intelligence" "$(probe container:$Q <<<"$own")" <<<"$own"
own="$(grep -vE '(^core-service|Core by)' <<<"$data_targets")
$edge_targets
$stub_targets
$storage_direct
s3-gateway 8333 S3 gateway by name
$GWW 8333 S3 gateway by its Worker address
$worker_ports
buggyshop 3001 BuggyShop by name
169.254.169.254 80 cloud metadata address"
expect closed "QA Intelligence" "$(probe container:$Q <<<"$own")" <<<"$own"
[[ $(docker run --rm --network container:$Q $IMG sh -c "$dns") == refused ]] && result ok "QA Intelligence: external DNS lookup refused" || result bad "QA Intelligence: external DNS lookup succeeded"

SHOP=$P-buggyshop-1
if [[ $(docker inspect -f '{{.State.Health.Status}}' $SHOP 2>/dev/null) == healthy ]]; then
  echo "== BuggyShop, the demo target"
  own="buggyshop 3001 BuggyShop"; expect open "Worker" "$(probe container:$WORKER <<<"$own")" <<<"$own"
  own="$(ip_of buggyshop demo-access) 3001 BuggyShop's published address"; expect closed "Worker" "$(probe container:$WORKER <<<"$own")" <<<"$own"
  own="127.0.0.1 3001 BuggyShop"; expect open "control inside BuggyShop" "$(probe container:$SHOP <<<"$own")" <<<"$own"
  own="$data_targets
$ml_targets
$edge_targets
$stub_targets
$storage_direct
kafka 9092 Kafka by name
$(ip_of kafka data) 9092 Kafka by IP
$(ip_of kafka worker) 9092 Kafka by its Worker address
s3-gateway 8333 S3 gateway by name
$GWW 8333 S3 gateway by IP
$worker_ports
169.254.169.254 80 cloud metadata address"
  expect closed "BuggyShop" "$(probe container:$SHOP <<<"$own")" <<<"$own"
  for server in "" 8.8.8.8; do
    ask="nslookup -type=a example.com $server >/dev/null 2>&1 && echo resolved || echo refused"; via=${server:-Docker}
    [[ $(docker run --rm --network ${P}_edge $IMG sh -c "$ask") == resolved ]] && result ok "control: external DNS through $via works on edge" || result bad "control: external DNS through $via does not work on edge"
    [[ $(docker run --rm --network container:$SHOP $IMG sh -c "$ask") == refused ]] && result ok "BuggyShop: external DNS lookup through $via refused" || result bad "BuggyShop: external DNS lookup through $via succeeded"
  done
  docker run --rm --network container:$SHOP $IMG getent hosts browser-worker >/dev/null && result ok "control: BuggyShop still resolves names on its own network" || result bad "control: BuggyShop resolves no names at all, so its DNS checks prove nothing"
  [[ $(docker exec $SHOP id -u) != 0 ]] && result ok "BuggyShop is not root" || result bad "BuggyShop runs as root"
  [[ $(docker port $SHOP) == "3001/tcp -> 127.0.0.1:${BUGGYSHOP_PORT:-3001}" ]] && result ok "BuggyShop is published on 127.0.0.1 only" || result bad "BuggyShop ports: $(docker port $SHOP)"
else
  echo "== BuggyShop is not running, so its checks were NOT run. Start the demo profile to include them."
fi

echo "== The gateway is not a proxy, from the Worker"
proxy=$(docker run --rm --network container:$WORKER $IMG sh -c '
  url=http://core-service:8080/actuator/health/liveness
  echo "forward $(curl -s -m 8 -x http://s3-gateway:8333 $url | grep -c "\"UP\"")"
  echo "connect $(curl -s -m 8 -p -x http://s3-gateway:8333 $url | grep -c "\"UP\"")"
  echo "host $(curl -s -m 8 -H "Host: core-service:8080" http://s3-gateway:8333/actuator/health/liveness | grep -c "\"UP\"")"
  printf "\0\0\0\0\0" > /tmp/empty
  echo "grpc $(curl -s -m 8 --http2-prior-knowledge -D - -o /dev/null -H "content-type: application/grpc" -H "te: trailers" --data-binary @/tmp/empty \
    http://s3-gateway:8333/messaging_pb.SeaweedS3IamCache/ListPolicies | grep -ci "^grpc-status: 0")"')
control=$(docker run --rm --network ${P}_data $IMG sh -c 'curl -s -m 8 http://core-service:8080/actuator/health/liveness | grep -c "\"UP\""')
[[ $control == 1 ]] && result ok "control: Core answers that address directly" || result bad "control: Core did not answer"
for kind in forward connect host grpc; do
  got=$(awk -v n=$kind '$1==n {print $2}' <<<"$proxy")
  [[ $got == 0 ]] && result ok "Gateway refuses the $kind attempt" || result bad "Gateway $kind attempt returned '${got:-nothing}'"
done

echo "== Object storage permissions, from the Worker"
s3=$(docker run --rm --network container:$WORKER -e S3_BUCKET -e S3_CORE_ACCESS_KEY -e S3_CORE_SECRET_KEY -e S3_WORKER_ACCESS_KEY -e S3_WORKER_SECRET_KEY $IMG sh -c '
  u=http://s3-gateway:8333; o=$u/$S3_BUCKET/isolation-test/probe.txt
  c() { n=$1; shift; echo "$n $(curl -s -o /tmp/$n -m 10 -w "%{http_code}" "$@")"; }
  w() { n=$1; shift; c $n --aws-sigv4 aws:amz:us-east-1:s3 --user "$S3_WORKER_ACCESS_KEY:$S3_WORKER_SECRET_KEY" "$@"; }
  w put -X PUT -H "Content-Type: text/plain" --data-binary probe $o
  w get $o
  w list "$u/$S3_BUCKET/"
  w put_other -X PUT --data-binary probe $u/isolation-other/probe.txt
  w delete -X DELETE $o
  w bulk -X POST -H "Content-Type: application/xml" --data-binary "<Delete><Object><Key>isolation-test/probe.txt</Key></Object></Delete>" "$u/$S3_BUCKET/?delete="
  echo "bulk_result $(grep -o AccessDenied /tmp/bulk)"
  w drop_bucket -X DELETE $u/$S3_BUCKET
  c anon_get $o
  c anon_list "$u/$S3_BUCKET/"
  c anon_put -X PUT --data-binary probe $u/$S3_BUCKET/isolation-test/anon.txt
  c core_get --aws-sigv4 aws:amz:us-east-1:s3 --user "$S3_CORE_ACCESS_KEY:$S3_CORE_SECRET_KEY" $o
  c core_put --aws-sigv4 aws:amz:us-east-1:s3 --user "$S3_CORE_ACCESS_KEY:$S3_CORE_SECRET_KEY" -X PUT --data-binary changed $o
  echo "core_body $(cat /tmp/core_get)"
  head -c 12582912 /dev/urandom > /tmp/big
  w big_put -X PUT -T /tmp/big $u/$S3_BUCKET/isolation-test/big.bin
  c big_get --aws-sigv4 aws:amz:us-east-1:s3 --user "$S3_CORE_ACCESS_KEY:$S3_CORE_SECRET_KEY" $u/$S3_BUCKET/isolation-test/big.bin
  cmp -s /tmp/big /tmp/big_get && echo "big_same yes" || echo "big_same no"')
while read -r name want note; do
  got=$(awk -v n="$name" '$1==n{print $2}' <<<"$s3")
  [[ $got == "$want" ]] && result ok "$note -> $got" || result bad "$note -> ${got:-no reply}, expected $want"
done <<'TABLE'
put 200 Worker key writes to the artifact bucket
core_get 200 control: the object exists and Core's key reads it
core_body probe control: its content survived the refused delete
get 403 Worker key cannot read
list 403 Worker key cannot list
delete 403 Worker key cannot delete
bulk_result AccessDenied Worker key cannot bulk delete
drop_bucket 403 Worker key cannot delete the bucket
put_other 403 Worker key cannot write to another bucket
anon_get 403 anonymous read refused
anon_list 403 anonymous list refused
anon_put 403 anonymous write refused
core_put 403 Core key cannot write
big_put 200 12 MB upload through the gateway
big_get 200 control: Core reads the 12 MB object
big_same yes the 12 MB object is unchanged
TABLE

echo
echo "$checks checks, $failures failed"
[[ $failures == 0 ]]
