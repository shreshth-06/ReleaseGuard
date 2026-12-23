#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
out=${1:-$(mktemp -d)}; mkdir -p "$out"; out=$(cd "$out" && pwd)
since=$(date -u +%Y-%m-%dT%H:%M:%SZ)
N=rg-discovery-check; . infra/tests/temporary-stack.sh
pw() { docker run --rm -i --ipc=host --user pwuser -v "$PWD/apps/buggyshop/node_modules:/work/node_modules:ro" -v "$out:/out" -w /work "$@"; }
IMG=mcr.microsoft.com/playwright:v1.66.1-noble
status=0
pw --network $N -e ADMIN_EMAIL -e ADMIN_PASSWORD -e BASE=http://$N-ui:8080 -v "$PWD/frontend/releaseguard-ui/node_modules/axe-core/axe.min.js:/work/axe.js:ro" \
  -v "$PWD/frontend/releaseguard-ui/e2e:/work/e2e:ro" $IMG node e2e/discovery.mjs || status=1
echo "== Independent count on the shop itself"
pw --network releaseguard_target $IMG node --input-type=module - <<'J' || status=1
import { readFileSync } from 'node:fs';
import { chromium } from 'playwright';
const all = JSON.parse(readFileSync('/out/elements.json')).filter((e) => e.stateKey === 'anonymous' && e.verification !== 'UNVERIFIED');
const browser = await chromium.launch(); let bad = 0;
for (const route of new Set(all.map((e) => e.route))) {
  const page = await browser.newPage(); await page.goto('http://buggyshop:3001' + route, { waitUntil: 'networkidle' });
  for (const e of all.filter((x) => x.route === route)) {
    const { strategy: s, role, value } = e.locator, o = { exact: true };
    const l = s === 'ROLE' ? page.getByRole(role, { name: value, ...o }) : s === 'LABEL' ? page.getByLabel(value, o) : s === 'TEXT' ? page.getByText(value, o)
      : s === 'PLACEHOLDER' ? page.getByPlaceholder(value, o) : page.getByTestId(value);
    const n = await l.count(); if (n !== e.matchCount) { bad++; console.log(`FAIL  ${e.elementKey} ${route} ${s} ${value}: ${n}, not ${e.matchCount}`); }
  }
  await page.close();
}
await browser.close(); console.log(`${bad ? 'FAIL' : 'PASS'}  ${all.length} elements counted again, ${bad} differ`); process.exit(bad || !all.length ? 1 : 0);
J
echo "== Test account values and defect names"
{
  docker exec $PG pg_dump -U "$POSTGRES_USER" -a $DB
  docker exec releaseguard-kafka-1 bash -c '/opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka:9092 --topic rg.worker.task.completed.v1 --from-beginning --timeout-ms 4000 2>/dev/null' || true
  docker exec releaseguard-kafka-1 bash -c '/opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka:9092 --topic rg.worker.task.requested.v1 --from-beginning --timeout-ms 4000 2>/dev/null' || true
  docker logs --since "$since" releaseguard-browser-worker-1 2>&1; docker logs $N-core 2>&1; cat "$out/elements.json" || true
} > "$out/searched.txt"
verify() { if [[ $1 == "$2" ]]; then echo "PASS  $3"; else echo "FAIL  $3: $1"; status=1; fi; }
verify "$(grep -c WORKER_TASK_COMPLETED "$out/searched.txt" | awk '{print ($1 > 0)}')" 1 "The search covers the Kafka results"
verify "$(grep -cF "$RG_QA_PASSWORD" "$out/searched.txt" || true)" 0 "The test password is nowhere"
verify "$(grep -ciF "$RG_QA_EMAIL" "$out/searched.txt" || true)" 0 "The test email is nowhere"
verify "$(docker exec $PG psql -U "$POSTGRES_USER" -d $DB -Atc "SELECT count(*) FROM discovered_elements e WHERE e.route = '/health' OR e::text ~ 'BUG-0'")" 0 "No health page or defect name among the elements"
verify "$(docker top releaseguard-browser-worker-1 -eo pid,args | grep -ciE "chrom|headless" || true)" 0 "No browser is left running in the Worker"
rm -f "$out/searched.txt"
exit $status
