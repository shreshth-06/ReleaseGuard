#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin"
set -a; . ./.env; set +a
N=rg-smoke-check; . infra/tests/temporary-stack.sh
py() { docker run --rm -i "$@" --entrypoint python releaseguard/qa-intelligence:0.1.0 -; }
saved=$(py --network $N -e ADMIN_EMAIL -e ADMIN_PASSWORD -e UI=http://$N-ui:8080 <<'P'
import http.cookiejar, json, os, urllib.error, urllib.request
jar = http.cookiejar.CookieJar(); web = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
def call(method, path, body=None):
    h = {"Content-Type": "application/json"} | {"X-XSRF-TOKEN": c.value for c in jar if c.name == "XSRF-TOKEN"}
    return json.load(web.open(urllib.request.Request(os.environ["UI"] + "/api/v1" + path, json.dumps(body).encode() if body else None, h, method=method)))
try: call("GET", "/auth/me")
except urllib.error.HTTPError: pass
call("POST", "/auth/login", {"email": os.environ["ADMIN_EMAIL"], "password": os.environ["ADMIN_PASSWORD"]})
p = call("POST", "/projects", {"projectKey": "BUGGYSHOP", "name": "BuggyShop", "initialEnvironment": {"name": "QA", "baseUrl": "http://buggyshop:3001",
    "allowedRoutePrefixes": ["/login", "/register", "/products", "/cart", "/checkout"], "healthCheckPath": "/health",
    "credentialRefs": {"QA_EMAIL": "env:RG_QA_EMAIL", "QA_PASSWORD": "env:RG_QA_PASSWORD"}}})
r = call("POST", "/requirements", {"projectId": p["id"], "title": "Checkout discount calculation", "priority": "HIGH", "markReady": True,
    "description": "As a customer, I want a valid coupon applied once so that the checkout total is correct.",
    "acceptanceCriteria": [{"description": "SAVE10 lowers the total by 10 percent once."}]})
env = call("GET", f"/projects/{p['id']}/environments")
env = (env if isinstance(env, list) else env["items"])[0]
print(json.dumps({"env": env, "requirement": {k: r[k] for k in ("displayKey", "status")}}))
P
)
export SAVED=$saved
echo "Saved and read back: $(python3 -I -c 'import json,os; d=json.loads(os.environ["SAVED"]); e=d["env"]; print(e["baseUrl"], e["allowedRoutePrefixes"], e["healthCheckPath"], d["requirement"])')"
echo "== From the Browser Worker's network place"
py --network container:releaseguard-browser-worker-1 -e SAVED <<'P'
import json, os, sys, urllib.request
e = json.loads(os.environ["SAVED"])["env"]; bad = 0
def check(name, ok):
    global bad; bad += not ok; print("PASS" if ok else "FAIL", "", name)
get = lambda path: urllib.request.urlopen(e["baseUrl"] + path, timeout=8)
h = json.load(get(e["healthCheckPath"]))
check(f"The stored health path answers: {h}", get(e["healthCheckPath"]).status == 200)
for path in e["allowedRoutePrefixes"]: check(f"The stored route {path} answers", get(path).status == 200)
sys.exit(bad > 0)
P
echo "== Chromium, on the target network"
docker run --rm -i --ipc=host --user pwuser --network releaseguard_target -e SAVED -e RG_QA_EMAIL -e RG_QA_PASSWORD \
  -v "$PWD/apps/buggyshop/node_modules:/work/node_modules:ro" -w /work mcr.microsoft.com/playwright:v1.66.1-noble node --input-type=module - <<'J'
import { chromium } from 'playwright';
const e = JSON.parse(process.env.SAVED).env;
let bad = 0; const check = (name, ok, detail = '') => { bad += !ok; console.log(ok ? 'PASS ' : 'FAIL ', name, ok ? '' : detail); };
const allowed = (url) => { const u = new URL(url); return u.origin === e.baseUrl && e.allowedRoutePrefixes.some((p) => u.pathname === p || u.pathname.startsWith(p + '/')); };
const secret = (name) => process.env[e.credentialRefs[name].replace('env:', '')];
const browser = await chromium.launch(); const page = await (await browser.newContext({ baseURL: e.baseUrl })).newPage();
page.setDefaultTimeout(8000);
const outside = new Set(); page.on('request', (r) => new URL(r.url()).origin !== e.baseUrl && outside.add(r.url()));
for (const path of e.allowedRoutePrefixes) {
  await page.goto(path); await page.getByRole('heading').first().waitFor();
  check(`${path} opens a page inside the stored routes`, allowed(page.url()), page.url());
}
await page.goto('/login');
await page.getByLabel('Email').fill(secret('QA_EMAIL')); await page.getByLabel('Password').fill(secret('QA_PASSWORD'));
await page.getByRole('button', { name: 'Sign in' }).click();
await page.waitForURL((u) => u.pathname !== '/login').catch(() => {});
check('The stored account references sign in to the shop', new URL(page.url()).pathname !== '/login' && allowed(page.url()), page.url());
check('The shop asked for nothing from other addresses', outside.size === 0, [...outside].join());
await browser.close(); process.exit(bad ? 1 : 0);
J
echo "== The saved requirement, proven by BuggyShop's own known tests"
apps/buggyshop/verify-defects.sh deployed
