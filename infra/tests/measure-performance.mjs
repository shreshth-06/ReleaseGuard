import { readFile, writeFile } from 'node:fs/promises';

const { BASE, ADMIN_EMAIL, ADMIN_PASSWORD, PART } = process.env;
const jar = new Map();
async function ask(method, path, data, headers = {}) {
  const r = await fetch(`${BASE}/api/v1${path}`, { method, body: data && JSON.stringify(data), headers: { 'Content-Type': 'application/json', Cookie: [...jar].map((c) => c.join('=')).join('; '), 'X-XSRF-TOKEN': jar.get('XSRF-TOKEN') ?? '', ...headers } });
  for (const c of r.headers.getSetCookie()) { const [, k, v] = /^([^=]+)=([^;]*)/.exec(c); jar.set(k, v); }
  const text = await r.text();
  return { status: r.status, size: text.length, body: text && JSON.parse(text) };
}
async function call(...a) {
  const r = await ask(...a);
  if (r.status >= 300) throw new Error(`${a[0]} ${a[1]}: ${r.status} ${JSON.stringify(r.body)}`);
  return r.body;
}
const pause = (ms) => new Promise((go) => setTimeout(go, ms));
const until = async (read, good) => {
  for (let i = 0; i < 900; i++) { const v = await read(); if (good(v)) return v; await pause(100); }
  throw new Error('It took longer than 90 seconds');
};
const timed = async (work) => { const t = performance.now(); const v = await work(); return [Math.round(performance.now() - t), v]; };
const key = () => ({ 'Idempotency-Key': crypto.randomUUID() });
await ask('GET', '/auth/me');
await call('POST', '/auth/login', { email: ADMIN_EMAIL, password: ADMIN_PASSWORD });

if (PART === 'prepare') {
  const project = await call('POST', '/projects', { name: 'BuggyShop', projectKey: 'SHOP', initialEnvironment: { name: 'QA', browser: 'CHROMIUM', baseUrl: 'http://buggyshop:3001', allowedRoutePrefixes: ['/login', '/products', '/cart'], healthCheckPath: '/health', credentialRefs: {} } });
  const env = project.environments[0].id;
  const need = await call('POST', '/requirements', { projectId: project.id, title: 'The cart can be opened', description: 'As a shopper, I want this to work, so that I can buy things.', priority: 'HIGH', tags: ['cart'], acceptanceCriteria: [{ description: 'The cart opens from the product list.' }, { description: 'The product list has a heading.' }], markReady: true });
  const [check] = await timed(async () => { await call('POST', `/environments/${env}/connection-check`); await until(() => call('GET', `/projects/${project.id}`), (p) => p.environments[0].lastCheck?.status === 'SUCCEEDED'); });
  const [found, list] = await timed(async () => { await call('POST', `/environments/${env}/discoveries`); return until(() => call('GET', `/environments/${env}/discoveries`), (all) => all[0].summary.status !== 'PENDING'); });
  const map = list[0].summary.id;
  const { items } = await call('GET', `/discoveries/${map}/elements?size=100`);
  const ref = (name) => ({ snapshotId: map, elementRef: items.find((e) => e.route === '/products' && e.accessibleName === name && e.verification === 'VERIFIED').elementKey });
  const write = async (title, path) => {
    const t = (await call('POST', '/test-cases', { projectId: project.id, environmentId: env, requirementId: need.id, criterionIds: ['AC-01'], title, objective: 'Measure a run in a real browser.', testType: 'FUNCTIONAL', priority: 'HIGH', preconditions: [], questions: [], submit: true,
      steps: [{ action: 'NAVIGATE', relativePath: '/products' }, { action: 'CLICK', ...ref('Add Trail Backpack to cart') }, { action: 'CLICK', ...ref('Cart') }], expectedAssertions: [{ action: 'ASSERT_URL_PATH', expectedPath: path, criterionId: 'AC-01', timeoutSeconds: 2 }] })).summary;
    await call('POST', `/test-cases/${t.id}/versions/${t.versionId}/approve`, { version: t.version });
    return t;
  };
  const good = await write('The cart opens from the list', '/cart');
  const bad = await write('The cart opens somewhere else', '/login');
  const run = async (t, more) => {
    const [submit, { runId }] = await timed(() => call('POST', '/test-runs', { projectId: project.id, environmentId: env, testCaseVersionIds: [t.versionId], retryCount: 0, ...more }, key()));
    const done = await until(() => call('GET', `/test-runs/${runId}`), (d) => !['QUEUED', 'RUNNING'].includes(d.summary.status));
    return { submit, runId, status: done.summary.status, ms: done.summary.durationMs, result: done.cases[0].resultId };
  };
  const passes = [];
  for (let i = 0; i < 5; i++) passes.push(await run(good, {}));
  const fails = [];
  for (let i = 0; i < 5; i++) fails.push(await run(bad, {}));
  for (const f of fails) await until(() => call('GET', `/test-results/${f.result}`), (r) => r.classification?.status === 'COMPLETED');
  console.log(`Connection check, asked until answered: ${check} ms`);
  console.log(`Discovery of 3 pages: ${found} ms, ${items.length} elements`);
  console.log(`Run request until 202: ${[...passes, ...fails].map((r) => r.submit).join(', ')} ms`);
  console.log(`Run of one passing test (${passes.map((r) => r.status)}): ${passes.map((r) => r.ms).join(', ')} ms`);
  console.log(`Run of one failing test with all evidence (${fails.map((r) => r.status)}): ${fails.map((r) => r.ms).join(', ')} ms`);
  await writeFile('/out/state.json', JSON.stringify({ project: project.id, env, need: need.id, test: good.id, run: passes[0].runId, result: fails[0].result }));
} else {
  const s = JSON.parse(await readFile('/out/state.json', 'utf8'));
  const bug = (await call('GET', '/bugs?size=1')).items[0].id;
  const busy = (await call('GET', '/projects?q=PERF1&size=1')).items[0].id;
  const reads = ['/auth/me', '/projects', `/projects/${s.project}`, '/requirements', `/requirements/${s.need}`, '/test-cases', '/test-cases?q=cart', `/test-cases/${s.test}`, '/test-runs', '/test-runs?status=FAILED', `/test-runs/${s.run}`, `/test-results/${s.result}`,
    '/bugs', `/bugs/${bug}`, '/investigations', `/regression/recommendations?bugId=${bug}`, '/audit-events', '/dashboard/summary', `/dashboard/summary?projectId=${busy}`, '/test-runs/export'];
  const spread = (all) => { all.sort((a, b) => a - b); const at = (p) => all[Math.min(all.length - 1, Math.ceil(all.length * p) - 1)].toFixed(1); return [at(0.5), at(0.95), at(1)]; };
  const once = async (path) => { const t = performance.now(); const r = await fetch(`${BASE}/api/v1${path}`, { headers: { Cookie: [...jar].map((c) => c.join('=')).join('; ') } }); const size = (await r.arrayBuffer()).byteLength; if (r.status !== 200) throw new Error(`${path}: ${r.status}`); return [performance.now() - t, size]; };
  let slow = 0;
  console.log('| Request | p50 ms | p95 ms | slowest ms | KB |\n|---|---:|---:|---:|---:|');
  for (const path of reads) {
    for (let i = 0; i < 30; i++) await once(path);
    const all = []; let size = 0;
    for (let i = 0; i < 100; i++) { const [ms, n] = await once(path); all.push(ms); size = n; }
    const [p50, p95, max] = spread(all);
    if (+p95 > 500) slow++;
    console.log(`| GET ${path.replace(/[0-9a-f-]{36}/g, '{id}')} | ${p50} | ${p95} | ${max} | ${(size / 1024).toFixed(1)} |`);
  }
  const writes = [];
  for (let i = 0; i < 60; i++) writes.push((await timed(() => call('POST', '/requirements', { projectId: s.project, title: `Measured ${i}`, description: 'As a shopper, I want this to work, so that I can buy things.', priority: 'LOW', tags: [], acceptanceCriteria: [{ description: 'It works as described here.' }], markReady: false })))[0]);
  const w = spread(writes.slice(10));
  if (+w[1] > 500) slow++;
  console.log(`| POST /requirements | ${w.join(' | ')} | |`);
  const mix = ['/projects', '/test-runs', '/bugs', '/dashboard/summary', '/test-cases'], many = [];
  const [span] = await timed(() => Promise.all(Array.from({ length: 10 }, async (_, u) => { for (let i = 0; i < 60; i++) many.push((await once(mix[(u + i) % mix.length]))[0]); })));
  const m = spread(many);
  if (+m[1] > 500) slow++;
  console.log(`| 10 people at once, 600 mixed reads in ${span} ms | ${m.join(' | ')} | |`);
  console.log(`${slow ? 'FAIL' : 'PASS'}  95 of 100 requests of every kind take at most 500 ms (${slow} kinds do not)`);
  process.exitCode = slow ? 1 : 0;
}
