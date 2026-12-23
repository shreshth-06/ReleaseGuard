#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
root=$PWD; C=rg-clean; out=${1:-$(mktemp -d)}; mkdir -p "$out"; out=$(cd "$out" && pwd); chmod 777 "$out"
work=$(mktemp -d); copy=$work/ReleaseGuard
checks=0; failures=0
check() { checks=$((checks + 1)); if [[ $2 == "$3" ]]; then echo "PASS  $1"; else echo "FAIL  $1: got '$2', expected '$3'"; failures=$((failures + 1)); fi; }
since() { echo "      $((SECONDS - $1)) s"; }
rows() {
  local q; q=$(docker exec $1-postgres-1 psql -U "$3" -d "$2" -Atc "SELECT string_agg(format('SELECT %L, count(*), md5(coalesce(string_agg(x::text, ''|'' ORDER BY x::text), '''')) FROM %I x', tablename, tablename), ' UNION ALL ' ORDER BY tablename) FROM pg_tables WHERE schemaname='public'")
  docker exec $1-postgres-1 psql -U "$3" -d "$2" -Atc "$q ORDER BY 1"
}
files() { docker run --rm --network container:$1-seaweedfs-1 -i releaseguard/qa-intelligence:0.1.0 python -I - "$2" <<'P'
import hashlib, json, sys, urllib.parse, urllib.request as u
seen = []
def walk(p):
    last = ""
    while True:
        r = json.load(u.urlopen(u.Request(f"http://127.0.0.1:8888/buckets/{sys.argv[1]}/{urllib.parse.quote(p)}?limit=1000&lastFileName={urllib.parse.quote(last)}", headers={"Accept": "application/json"})))
        for e in r.get("Entries") or []:
            n = p + e["FullPath"].rsplit("/", 1)[1]
            if e["Mode"] >> 31 & 1: walk(n + "/")
            else: seen.append(n + " " + hashlib.sha256(u.urlopen("http://127.0.0.1:8888/buckets/" + sys.argv[1] + "/" + urllib.parse.quote(n)).read()).hexdigest())
        if not r.get("ShouldDisplayLoadMore"): return
        last = r["LastFileName"]
walk("")
print(len(seen), hashlib.sha256("\n".join(sorted(seen)).encode()).hexdigest())
P
}
setting() { sed -n "s/^$2=//p" "$1/.env" | tail -n 1; }
exits() { docker ps -a --filter "label=com.docker.compose.project=$1" --filter label=com.docker.compose.oneoff=False --format '{{.Names}}' | xargs docker inspect -f '{{.State.ExitCode}} {{.Name}}' | grep -vE '^(0|143) ' || true; }
clean() { (cd "$copy" && env -i HOME="$HOME" PATH="$PATH" COMPOSE_PROJECT_NAME=$C ${DEFECT+BUGGYSHOP_DEFECTS="$DEFECT"} "$@"); }
own() { env -i HOME="$HOME" PATH="$PATH" infra/compose.sh --profile app --profile demo "$@"; }
finish() {
  echo "== Remove the copy, start your own stack again"
  if [[ -x $copy/infra/compose.sh && -e $copy/.env ]]; then clean infra/compose.sh --profile app --profile demo down -v --remove-orphans >/dev/null 2>&1 || true; fi
  rm -rf "$work"
  own up -d --no-build --wait >/dev/null 2>&1 || echo "Start your stack: infra/compose.sh --profile app --profile demo up -d"
}
trap finish EXIT
db=$(setting . POSTGRES_DB); user=$(setting . POSTGRES_USER); bucket=$(setting . S3_BUCKET); bucket=${bucket:-releaseguard-artifacts}
before=$(rows releaseguard "$db" "$user"); stored=$(files releaseguard "$bucket")

echo "== Stop your own stack, and keep its data"
t=$SECONDS; own stop >/dev/null 2>&1; since $t
check "Every container ended by itself, none was killed" "$(exits releaseguard)" ""
own down >/dev/null 2>&1

echo "== A clean copy"
mkdir -p "$copy"
tar -C "$root" --exclude node_modules --exclude target --exclude dist --exclude .venv --exclude .env --exclude backups --exclude .DS_Store --exclude __pycache__ -cf - . | tar -C "$copy" -xf -
check "It has no secrets" "$(find "$copy" -name '.env' -o -name '*.pem' | wc -l | xargs)" 0
clean infra/init-env.sh
check "It made its own secrets, readable by you only" "$(grep -c change-me "$copy/.env" || true) $(stat -f %Lp "$copy/.env")" "0 600"
check "It has no data yet" "$(docker volume ls -q --filter name=^${C}_ | wc -l | xargs)" 0
t=$SECONDS; clean infra/compose.sh --profile app --profile demo build >"$out/build.txt" 2>&1 && built=yes || built=no
check "All images build" $built yes; since $t
t=$SECONDS; DEFECT=BUG-04 clean infra/compose.sh --profile app --profile demo up -d --no-build --wait >"$out/up.txt" 2>&1 && up=yes || up=no
check "Everything starts, in the right order, from empty volumes" $up yes; since $t
part() {
  docker run --rm -i --ipc=host --user pwuser --network ${C}_edge -e ADMIN_EMAIL="$(setting "$copy" ADMIN_EMAIL)" -e ADMIN_PASSWORD="$(setting "$copy" ADMIN_PASSWORD)" -e BASE=http://releaseguard-ui:8080 -e PART="$1" \
    -v "$root/apps/buggyshop/node_modules:/work/node_modules:ro" -v "$root/frontend/releaseguard-ui/e2e:/work/e2e:ro" -v "$out:/out" -w /work mcr.microsoft.com/playwright:v1.66.1-noble node e2e/journey.mjs || failures=$((failures + 1))
}
echo "== The whole journey"
part defect
DEFECT= clean infra/compose.sh --profile demo up -d --no-build --wait buggyshop >/dev/null 2>&1
part repaired
saved=$(rows $C releaseguard releaseguard); kept=$(files $C releaseguard-artifacts)

echo "== Backup, loss and restore"
t=$SECONDS; clean infra/backup.sh backups/first; since $t
docker exec $C-postgres-1 psql -U releaseguard -d releaseguard -qc "DROP TABLE bug_reports CASCADE; TRUNCATE test_runs CASCADE" 2>/dev/null
docker exec $C-seaweedfs-1 sh -c 'echo "fs.rm -rf /buckets/releaseguard-artifacts/" | weed shell -master=127.0.0.1:9333 -filer=127.0.0.1:8888' >/dev/null 2>&1
check "The data is really gone" "$([[ $(rows $C releaseguard releaseguard) != "$saved" && $(files $C releaseguard-artifacts 2>/dev/null || echo none) != "$kept" ]] && echo yes)" yes
check "A damaged backup is refused" "$(cp -R "$copy/backups/first" "$copy/backups/bad"; printf x >> "$copy/backups/bad/database.dump"; clean infra/restore.sh backups/bad <<<restore 2>&1 | tail -1)" "This backup is damaged or incomplete. Nothing was changed."
t=$SECONDS; clean infra/restore.sh backups/first <<<restore; since $t
check "Every row is back" "$(rows $C releaseguard releaseguard)" "$saved"
check "Every evidence file is back, byte for byte" "$(files $C releaseguard-artifacts)" "$kept"
part remembered

echo "== Stop everything and start it again"
clean infra/compose.sh --profile app --profile demo stop >/dev/null 2>&1
check "Every container ended by itself, none was killed" "$(exits $C)" ""
saved=$(clean infra/compose.sh --profile app --profile demo down >/dev/null 2>&1; docker volume ls -q --filter name=^${C}_ | wc -l | xargs)
check "Its five volumes stay" "$saved" 5
t=$SECONDS; clean infra/compose.sh --profile app --profile demo up -d --no-build --wait >/dev/null 2>&1 && up=yes || up=no
check "It starts again" $up yes; since $t
part remembered
check "Core, the Worker and QA Intelligence logged no error since" "$(for s in core-service browser-worker qa-intelligence; do docker logs $C-$s-1 2>&1 | grep -cE '(^| )ERROR |"level":"ERROR"' || true; done | xargs)" "0 0 0"
trap - EXIT; finish
check "Your own database is exactly as before" "$(rows releaseguard "$db" "$user")" "$before"
check "Your own evidence is exactly as before" "$(files releaseguard "$bucket")" "$stored"
check "Nothing of the copy is left" "$(docker ps -aq --filter label=com.docker.compose.project=$C | wc -l | xargs) $(docker volume ls -q --filter name=^${C}_ | wc -l | xargs) $(docker network ls -q --filter name=^${C}_ | wc -l | xargs)" "0 0 0"
echo; echo "$checks checks and 4 parts of the journey, $failures failed"
[[ $failures == 0 ]]
