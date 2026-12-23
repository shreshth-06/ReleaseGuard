import { readFile, writeFile } from 'node:fs/promises';
import { chromium } from 'playwright';

const { BASE, ADMIN_EMAIL, ADMIN_PASSWORD, PART } = process.env;
let failures = 0, checks = 0;
const check = (name, ok, detail = '') => {
  checks++;
  if (!ok) failures++;
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${ok ? '' : `: ${detail}`}`);
};
const browser = await chromium.launch();
const context = await browser.newContext({ viewport: { width: 1280, height: 900 }, baseURL: BASE });
const page = await context.newPage();
page.setDefaultTimeout(10_000);
const seen = (locator, timeout = 10_000) => locator.first().waitFor({ timeout }).then(() => true, () => false);
async function call(method, path, data, headers = {}) {
  const token = (await context.cookies()).find((c) => c.name === 'XSRF-TOKEN')?.value ?? '';
  const r = await context.request.fetch(`/api/v1${path}`, { method, headers: { 'X-XSRF-TOKEN': decodeURIComponent(token), ...headers }, ...(data && { data }) });
  if (r.status() >= 300) throw new Error(`${method} ${path}: ${r.status()} ${await r.text()}`);
  return r.json();
}
const until = async (read, good, seconds) => {
  const end = Date.now() + seconds * 1000;
  for (;;) {
    const value = await read();
    if (good(value) || Date.now() > end) return value;
    await page.waitForTimeout(500);
  }
};
let keys = 0;
const start = async (state, versions) =>
  (await call('POST', '/test-runs', { projectId: state.project, environmentId: state.environment, testCaseVersionIds: versions, retryCount: 0 }, { 'Idempotency-Key': `${PART}-${Date.now()}-${++keys}` })).runId;
const ended = (id, seconds) => until(() => call('GET', `/test-runs/${id}`), (d) => !['QUEUED', 'RUNNING'].includes(d.summary.status), seconds);
const result = (id) => call('GET', `/test-results/${id}`);
const classified = (id, status, seconds) => until(() => result(id), (r) => r.classification?.status === status, seconds);
const save = (state) => writeFile('/out/state.json', JSON.stringify(state));
const region = (name) => page.getByRole('region', { name: `Suggested cause of ${name}` });
async function open(run, test) {
  await page.goto(`/executions/${run}`);
  const part = region(test);
  if (!(await seen(part, 4000))) await page.locator('summary', { hasText: test }).first().click();
  await part.waitFor();
  return part;
}
async function inspect(name) {
  await page.evaluate(await readFile('axe.js', 'utf8'));
  const found = await page.evaluate(async () => (await axe.run()).violations.map((v) => `${v.id} ${v.nodes[0].html}`.slice(0, 200)));
  check(`${name}: accessibility, with contrast`, found.length === 0, found.join(' | '));
  await page.screenshot({ path: `/out/${name.replaceAll(/\W+/g, '-')}-desktop.png`, fullPage: true });
  await page.setViewportSize({ width: 375, height: 812 });
  await page.waitForTimeout(300);
  const over = await page.evaluate(() => document.documentElement.scrollWidth - innerWidth);
  check(`${name}: fits a phone`, over <= 0, `${over}px too wide`);
  await page.screenshot({ path: `/out/${name.replaceAll(/\W+/g, '-')}-phone.png`, fullPage: true });
  await page.setViewportSize({ width: 1280, height: 900 });
}

async function prepare() {
  const project = await call('POST', '/projects', { name: 'BuggyShop', projectKey: 'SHOP', initialEnvironment: {
    name: 'QA', browser: 'CHROMIUM', baseUrl: 'http://buggyshop:3001', allowedRoutePrefixes: ['/products', '/products/trail-backpack', '/cart'], healthCheckPath: '/health', credentialRefs: {} } });
  const environment = project.environments[0].id;
  await call('POST', `/environments/${environment}/connection-check`);
  await until(() => call('GET', `/projects/${project.id}`), (p) => p.environments[0].lastCheck?.status === 'SUCCEEDED', 30);
  await call('POST', `/environments/${environment}/discoveries`);
  const [map] = await until(() => call('GET', `/environments/${environment}/discoveries`), (d) => d[0].summary.status !== 'PENDING', 90);
  const { items } = await call('GET', `/discoveries/${map.summary.id}/elements?size=100`);
  const ref = (test) => ({ snapshotId: map.summary.id, elementRef: items.find((e) => e.verification === 'VERIFIED' && test(e)).elementKey });
  const write = async (title, steps, expectedAssertions) => {
    const t = (await call('POST', '/test-cases', { projectId: project.id, environmentId: environment, title, objective: 'Verify it in a real browser.', testType: 'FUNCTIONAL', priority: 'HIGH', steps, expectedAssertions, submit: true })).summary;
    await call('POST', `/test-cases/${t.id}/versions/${t.versionId}/approve`, { version: t.version });
    return { version: t.versionId, key: t.displayKey };
  };
  const stock = await write('Stock is shown', [{ action: 'NAVIGATE', relativePath: '/products/trail-backpack' }],
    [{ action: 'ASSERT_TEXT', ...ref((e) => e.testId === 'stock'), expectedText: 'In stock', matchMode: 'EXACT', timeoutSeconds: 3 }]);
  const wrong = await write('A mistake in the test', [{ action: 'NAVIGATE', relativePath: '/cart' }],
    [{ action: 'ASSERT_TEXT', ...ref((e) => e.route === '/products' && e.accessibleName === 'Add Trail Backpack to cart'), expectedText: 'Buy', matchMode: 'EXACT', timeoutSeconds: 1 }]);
  return { project: project.id, environment, stock, wrong };
}

function rule(outcomes) {
  const latest = outcomes.slice(0, 10);
  const passes = latest.filter((o) => o === 'PASSED').length;
  return { comparableRuns: latest.length, passes, failures: latest.length - passes, flaky: latest.length >= 5 && passes > 0 && passes < latest.length };
}

const parts = {
  async main() {
    const state = await prepare();
    const ids = [];
    for (let i = 0; i < 9; i++) ids.push(await start(state, [state.stock.version, state.wrong.version]));
    const runs = [];
    for (const id of ids) runs.push(await ended(id, 120));
    const order = (r) => r.summary.completedAt;
    runs.sort((a, b) => (order(a) < order(b) ? -1 : 1));
    console.log(`      Ended in the order ${runs.map((r) => r.summary.displayKey.slice(-1)).join(' ')}`);
    const stock = runs.map((r) => r.cases[0]), wrong = runs.map((r) => r.cases[1]);
    console.log(`      Stock: ${stock.map((c) => c.status).join(' ')}. Mistake: ${wrong.map((c) => c.status).join(' ')}. Build ${runs[0].buildLabel}`);
    check('The stock test is really unsteady on one build', new Set(stock.map((c) => c.status)).size === 2 && new Set(runs.map((r) => r.buildLabel)).size === 1);
    const answers = new Map();
    for (const c of [...stock, ...wrong].filter((c) => c.status !== 'PASSED')) answers.set(c.resultId, await classified(c.resultId, 'COMPLETED', 30));
    check('Every failed result was classified', [...answers.values()].every((r) => r.classification?.status === 'COMPLETED'), `${answers.size} failed results`);
    const passed = await Promise.all(stock.filter((c) => c.status === 'PASSED').map((c) => result(c.resultId)));
    check('No passed result was', passed.length > 0 && passed.every((r) => r.classification === null));
    let same = 0, all = 0, flaky = null, short = null;
    for (const list of [stock, wrong]) {
      list.forEach((c, i) => {
        const k = answers.get(c.resultId)?.classification;
        if (!k) return;
        all++;
        const expected = rule(list.slice(0, i + 1).reverse().map((x) => x.status));
        const f = k.flakiness;
        if (Object.entries(expected).every(([name, value]) => f[name] === value) && (f.status === 'CALCULATED') === expected.comparableRuns >= 5) same++;
        else console.log('      ', JSON.stringify({ expected, f }));
        if (list === stock && f.flaky) flaky = { run: runs[i].summary.id, k };
        if (f.status === 'INSUFFICIENT_HISTORY') short ??= { run: runs[i].summary.id, test: list === stock ? state.stock.key : state.wrong.key };
      });
    }
    check('Flaky, not flaky and too little history are as the rule says', same === all && all >= 9, `${same} of ${all}`);
    check('The unsteady test is called flaky', flaky !== null);
    const steady = answers.get(wrong.at(-1).resultId).classification;
    check('The test that always fails is not', steady.flakiness.status === 'CALCULATED' && !steady.flakiness.flaky, JSON.stringify(steady.flakiness));
    const list = [...answers.values()];
    check('Every answer names its model and has a score from 0 to 1', list.every(({ classification: k }) => k.modelVersion.startsWith('failure-classifier-') && k.score >= 0 && k.score <= 1 && k.signals.length > 2));
    console.log(`      Answers: ${JSON.stringify(Object.groupBy(list.map((r) => r.classification.category), (x) => x), (k, v) => (Array.isArray(v) ? v.length : v))}`);
    check('Results stay failed', list.every((r) => ['FAILED', 'TIMED_OUT', 'ERROR'].includes(r.result.status)));
    if (flaky) {
      const part = await open(flaky.run, state.stock.key);
      check('The page shows the flaky test with its numbers', new RegExp(`Flaky test: ${flaky.k.flakiness.passes} passed and ${flaky.k.flakiness.failures} failed`).test(await part.textContent()), await part.textContent());
      check('It shows no percentage', !/\d ?%/.test(await part.textContent()));
      await inspect('flaky result');
    }
    if (short) {
      const part = await open(short.run, short.test);
      check('The page says when the history is too short', /too little history: \d comparable runs?, at least 5 are needed/.test(await part.textContent()), await part.textContent());
    }
    await save({ ...state, run: ids[0], failed: wrong[0].resultId });
  },
  async down(state) {
    const id = await start(state, [state.wrong.version]);
    const run = await ended(id, 60);
    check('Without QA Intelligence the run ends as usual', run.summary.status === 'FAILED' && run.cases[0].status === 'FAILED', run.summary.status);
    check('The classification is waiting', (await result(run.cases[0].resultId)).classification.status === 'PENDING');
    const part = await open(id, state.wrong.key);
    check('The page says that the result does not depend on it', /Being worked out/.test(await part.textContent()));
    check('After the time limit the page changes by itself', await seen(part.getByText(/No suggestion arrived in time/), 40_000));
    await inspect('no answer');
    await part.getByRole('button', { name: 'Ask again' }).click();
    check('It can be asked for again', await seen(part.getByText(/Being worked out/)));
    check('The result is still failed', (await ended(id, 1)).cases[0].status === 'FAILED');
    await save({ ...state, late: run.cases[0].resultId, lateRun: id });
  },
  async back(state) {
    const late = await classified(state.late, 'COMPLETED', 40);
    check('The late answer arrives by itself', late.classification?.status === 'COMPLETED', JSON.stringify(late.classification));
    const part = await open(state.lateRun, state.wrong.key);
    check('And is shown', /Model score|not clear enough|does not know/.test(await part.textContent()));
  },
};

await page.goto('/');
await page.getByLabel('Email').fill(ADMIN_EMAIL);
await page.getByLabel('Password', { exact: true }).fill(ADMIN_PASSWORD);
await page.getByRole('button', { name: 'Sign in', exact: true }).click();
await page.getByRole('button', { name: /Sign out/ }).first().waitFor();
const state = PART === 'main' ? null : JSON.parse(await readFile('/out/state.json', 'utf8'));
await parts[PART](state).catch((e) => check(`Part ${PART}`, false, e.message));
await browser.close();
console.log(`      ${checks - failures} of ${checks} checks passed`);
process.exit(failures ? 1 : 0);
