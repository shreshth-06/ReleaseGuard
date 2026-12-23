import { createHash } from 'node:crypto';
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
const problems = [];
page.on('pageerror', (e) => problems.push(e.message));
page.on('console', (m) => m.type() === 'error' && /Content Security/.test(m.text()) && problems.push(m.text()));
const button = (name, scope = page) => scope.getByRole('button', { name, exact: true });
const link = (name, scope = page) => scope.getByRole('link', { name, exact: true });
const seen = (locator, timeout = 10_000) => locator.first().waitFor({ timeout }).then(() => true, () => false);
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
async function call(method, path, data, headers = {}) {
  const token = (await context.cookies()).find((c) => c.name === 'XSRF-TOKEN')?.value ?? '';
  const r = await context.request.fetch(`/api/v1${path}`, { method, headers: { 'X-XSRF-TOKEN': decodeURIComponent(token), ...headers }, ...(data && { data }) });
  const body = await r.text();
  return { status: r.status(), body: /json/.test(r.headers()['content-type'] ?? '') ? JSON.parse(body) : body };
}
async function must(method, path, data, headers) {
  const r = await call(method, path, data, headers);
  if (r.status >= 300) throw new Error(`${method} ${path}: ${r.status} ${JSON.stringify(r.body)}`);
  return r.body;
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
const key = () => `${PART}-${Date.now()}-${++keys}`;
const detail = (id) => must('GET', `/test-runs/${id}`);
const ended = (id, seconds = 60) => until(() => detail(id), (d) => !['QUEUED', 'RUNNING'].includes(d.summary.status), seconds);
const start = async (state, versions) =>
  (await must('POST', '/test-runs', { projectId: state.project, environmentId: state.environment, testCaseVersionIds: versions, retryCount: 0, stepTimeoutSeconds: 60 }, { 'Idempotency-Key': key() })).runId;

async function prepare() {
  const project = await must('POST', '/projects', {
    name: 'BuggyShop',
    projectKey: 'SHOP',
    initialEnvironment: {
      name: 'QA', browser: 'CHROMIUM', baseUrl: 'http://buggyshop:3001', allowedRoutePrefixes: ['/login', '/products', '/cart'], healthCheckPath: '/health',
      credentialRefs: { QA_EMAIL: 'env:RG_QA_EMAIL', QA_PASSWORD: 'env:RG_QA_PASSWORD' },
    },
  });
  const environment = project.environments[0].id;
  const early = await call('POST', '/test-runs', { projectId: project.id, environmentId: environment, testCaseVersionIds: [project.id] }, { 'Idempotency-Key': key() });
  check('Nothing runs before the environment was reached', early.status === 409 && early.body.code === 'ENVIRONMENT_NOT_CONNECTED', JSON.stringify(early));
  await must('POST', `/environments/${environment}/connection-check`);
  await until(() => must('GET', `/projects/${project.id}`), (p) => p.environments[0].lastCheck?.status === 'SUCCEEDED', 30);
  const discover = async () => {
    await must('POST', `/environments/${environment}/discoveries`);
    const all = await until(() => must('GET', `/environments/${environment}/discoveries`), (d) => d[0].summary.status !== 'PENDING', 90);
    const elements = await must('GET', `/discoveries/${all[0].summary.id}/elements?size=100`);
    return { id: all[0].summary.id, find: (state, test) => elements.items.find((e) => e.stateKey === state && e.verification === 'VERIFIED' && test(e)) };
  };
  const inShop = (map, name) => map.find('anonymous', (e) => e.route === '/products' && e.accessibleName === name);
  const first = await discover();
  const at = (e) => ({ snapshotId: first.id, elementKey: e.elementKey });
  const journey = await must('POST', `/environments/${environment}/journeys`, {
    stateKey: 'cart-filled',
    steps: [{ action: 'NAVIGATE', relativePath: '/products' }, { action: 'CLICK', element: at(inShop(first, 'Add Trail Backpack to cart')) }, { action: 'CLICK', element: at(inShop(first, 'Cart')) }],
  });
  await must('POST', `/journeys/${journey.id}/approve`, { version: journey.version });
  const map = await discover();
  const ref = (e) => ({ snapshotId: map.id, elementRef: e.elementKey });
  const content = (title, steps, expectedAssertions) => ({ projectId: project.id, environmentId: environment, title, objective: 'Verify it in a real browser.', testType: 'FUNCTIONAL', priority: 'HIGH', steps, expectedAssertions, submit: true });
  const write = async (title, steps, expectedAssertions) => {
    const t = (await must('POST', '/test-cases', content(title, steps, expectedAssertions))).summary;
    await must('POST', `/test-cases/${t.id}/versions/${t.versionId}/approve`, { version: t.version });
    return t;
  };
  const cart = (test) => map.find('cart-filled', test);
  const login = (name) => map.find('anonymous', (e) => e.route === '/login' && ['textbox', 'button'].includes(e.role) && e.accessibleName === name);
  const coupon = await write('A coupon applies once', [
    { action: 'NAVIGATE', relativePath: '/products' },
    { action: 'CLICK', ...ref(inShop(map, 'Add Trail Backpack to cart')) },
    { action: 'CLICK', ...ref(inShop(map, 'Cart')) },
    { action: 'FILL', ...ref(cart((e) => e.accessibleName === 'Coupon code')), literal: 'SAVE10' },
    { action: 'CLICK', ...ref(cart((e) => e.accessibleName === 'Apply coupon')) },
    { action: 'SCREENSHOT', label: 'Coupon applied' },
  ], [{ action: 'ASSERT_TEXT', ...ref(cart((e) => e.testId === 'total')), expectedText: '₹2,250', matchMode: 'EXACT', timeoutSeconds: 3 }]);
  const signIn = await write('A shopper signs in', [
    { action: 'NAVIGATE', relativePath: '/login' },
    { action: 'FILL', ...ref(login('Email')), valueRef: 'QA_EMAIL' },
    { action: 'FILL', ...ref(login('Password')), valueRef: 'QA_PASSWORD' },
    { action: 'CLICK', ...ref(login('Sign in')) },
  ], [{ action: 'ASSERT_URL_PATH', expectedPath: '/products' }]);
  const slow = await write('A text that never comes', [{ action: 'NAVIGATE', relativePath: '/login' }],
    [{ action: 'ASSERT_TEXT', ...ref(login('Sign in')), expectedText: 'Never', matchMode: 'EXACT', timeoutSeconds: 60 }]);
  const draft = (await must('POST', '/test-cases', content('Not approved yet', [{ action: 'NAVIGATE', relativePath: '/login' }], [{ action: 'ASSERT_URL_PATH', expectedPath: '/login' }]))).summary;
  return { project: project.id, environment, coupon, signIn, slow, draft };
}

const save = (state) => writeFile('/out/state.json', JSON.stringify(state));
const parts = {
  async main() {
    const state = await prepare();
    const refused = await call('POST', '/test-runs', { projectId: state.project, environmentId: state.environment, testCaseVersionIds: [state.draft.versionId] }, { 'Idempotency-Key': key() });
    check('A test that nobody approved does not run', refused.status === 422 && refused.body.fieldErrors[0].code === 'NOT_APPROVED', JSON.stringify(refused));

    await page.goto(`/test-cases/${state.coupon.id}`);
    await link('Run').click();
    check('The approved test is chosen already', await page.getByRole('checkbox', { name: /A coupon applies once/ }).isChecked({ timeout: 10_000 }));
    check('Only approved tests are offered', (await page.getByRole('group', { name: 'Approved tests' }).getByRole('checkbox').count()) === 3);
    await page.getByRole('checkbox', { name: /A shopper signs in/ }).check();
    await page.getByLabel(/Run note/).fill('Both tests');
    await inspect('new run');
    await button('Start run').click();
    check('The run is accepted', await seen(page.getByRole('heading', { name: 'SHOP-RUN-001' })));
    const live = await seen(page.getByText('Running. This page updates by itself.'), 20_000);
    const steps = await seen(page.getByRole('table', { name: /Steps of try 1/ }), 20_000);
    check('Progress is shown while it runs', live && steps && (await page.getByText('Running. This page updates by itself.').isVisible()));
    check('The page learns the end by itself', await seen(page.getByText(/^Failed\./), 60_000));
    const id = page.url().split('/').pop();
    await page.getByRole('table', { name: 'Steps of try 2, SHOP-TC-001' }).waitFor();
    const run = await detail(id);
    const [a, b] = run.cases;
    check('The defect is found and the other test passes', a.status === 'FAILED' && a.attempts === 2 && b.status === 'PASSED' && b.attempts === 1, JSON.stringify(run.cases));
    check('The first failure says what was seen', /Expected: Says “₹2,250”\. Actual: ₹2,025\./.test(a.failureSummary), a.failureSummary);
    check('The run knows the build', run.buildLabel === '1.0.0+BUG-04', run.buildLabel);
    const shown = () => page.locator('.shots img').evaluateAll((all) => all.filter((i) => i.naturalWidth > 300).length);
    await page.locator('.shots').last().scrollIntoViewIfNeeded();
    check('Screenshots are shown', (await until(shown, (n) => n >= 2, 10)) >= 2, String(await shown()));
    await inspect('failed run');

    const files = [];
    for (const c of run.cases) for (const t of (await must('GET', `/test-results/${c.resultId}`)).attempts) files.push(...t.artifacts);
    const stored = files.filter((f) => f.state === 'STORED');
    const kinds = new Set(stored.map((f) => f.type));
    check('Every kind of evidence is stored', kinds.size === 4, [...kinds].join());
    check('No file is missing without a reason', files.every((f) => f.state === 'STORED' || f.reasonCode), JSON.stringify(files.filter((f) => f.state !== 'STORED')));
    console.log(`      ${files.length} evidence records: ${[...new Set(files.map((f) => `${f.type} ${f.state} ${f.reasonCode ?? ''}`.trim()))].join(', ')}`);
    let same = 0;
    for (const f of stored) {
      const r = await context.request.get(`/api/v1/artifacts/${f.id}/download`);
      const body = await r.body();
      await writeFile(`/out/evidence-${f.id}`, body);
      if (r.status() === 200 && `sha256:${createHash('sha256').update(body).digest('hex')}` === f.sha256) same++;
    }
    check('Every stored file is delivered unchanged', same === stored.length, `${same} of ${stored.length}`);
    const anonymous = await (await browser.newContext({ baseURL: BASE })).request.get(`/api/v1/artifacts/${stored[0].id}/download`);
    check('Nobody reads evidence without signing in', anonymous.status() === 401, String(anonymous.status()));
    const again = key();
    const body = { projectId: state.project, environmentId: state.environment, testCaseVersionIds: [state.signIn.versionId] };
    const thrice = await Promise.all([1, 2, 3].map(() => call('POST', '/test-runs', body, { 'Idempotency-Key': again })));
    check('The same request three times makes one run', thrice.every((r) => r.status === 202) && new Set(thrice.map((r) => r.body.runId)).size === 1, JSON.stringify(thrice));
    check('That run passes', (await ended(thrice[0].body.runId)).summary.status === 'PASSED');
    await save({ ...state, first: id });
  },
  async healthy(state) {
    await page.goto(`/executions/${state.first}`);
    await button('Run again').click();
    await button('Run again', page.getByRole('dialog')).click();
    check('After the fix the same tests pass', await seen(page.getByText(/^Passed\./), 60_000));
    check('The run names the one it repeats', await seen(link('SHOP-RUN-001')));
    await inspect('passed run');
    await page.goto('/executions/new');
    await page.getByLabel('Project').selectOption({ label: 'BuggyShop' });
    await page.getByRole('checkbox', { name: /never comes/ }).check();
    await page.getByRole('checkbox', { name: /signs in/ }).check();
    await page.getByLabel('Step time limit, in seconds').fill('60');
    await button('Start run').click();
    await seen(page.getByText('Running. This page updates by itself.'), 20_000);
    await page.getByRole('table').first().waitFor();
    await button('Cancel run').click();
    const at = Date.now();
    await button('Cancel run', page.getByRole('dialog')).click();
    check('A running test can be cancelled', await seen(page.getByText(/^Cancelled\./), 20_000));
    console.log(`      cancelled after ${((Date.now() - at) / 1000).toFixed(1)} s`);
    const run = await detail(page.url().split('/').pop());
    const { counts } = run.summary;
    check('What was not finished counts as cancelled', counts.cancelled === 2, JSON.stringify(counts));
    await page.getByRole('navigation', { name: 'Main navigation' }).getByRole('link', { name: 'Execution centre' }).click();
    await seen(page.getByRole('region', { name: 'Test runs' }));
    await inspect('execution centre');
    const csv = await call('GET', '/test-runs/export?status=CANCELLED');
    check('The history can be exported', csv.status === 200 && csv.body.trim().split('\n').length === 2, JSON.stringify(csv));
    await page.goto('/projects');
    check('The project shows its latest run', await seen(link(run.summary.displayKey)));
  },
  async crash(state) {
    const id = await start(state, [state.signIn.versionId, state.slow.versionId]);
    const run = await until(() => detail(id), (d) => d.cases[0].status === 'PASSED', 40);
    check('One result is in and the next test runs', run.cases[0].status === 'PASSED' && run.summary.status === 'RUNNING', run.summary.status);
    await save({ ...state, lost: id });
  },
  async coreaway(state) {
    const id = await start(state, [state.signIn.versionId, state.slow.versionId]);
    const run = await until(() => detail(id), (d) => d.cases[0].status === 'PASSED', 40);
    check('One result is in and the next test runs', run.summary.status === 'RUNNING', run.summary.status);
    await save({ ...state, away: id });
  },
  async coreback(state) {
    const run = await ended(state.away, 90);
    const tries = await Promise.all(run.cases.map(async (c) => (await must('GET', `/test-results/${c.resultId}`)).attempts.length));
    check('The run that went on without Core ends with its real results', run.summary.errorCode === null && run.cases[0].status === 'PASSED' && ['FAILED', 'TIMED_OUT'].includes(run.cases[1].status) && !['ERROR', 'QUEUED', 'RUNNING'].includes(run.summary.status), JSON.stringify(run.summary));
    check('Every test was tried and stored once', tries.join() === '1,1', tries.join());
  },
  async storage(state) {
    const run = await ended(await start(state, [state.signIn.versionId]), 90);
    check('A test passes although the evidence store is down', run.summary.status === 'PASSED', JSON.stringify(run.summary));
    const files = (await must('GET', `/test-results/${run.cases[0].resultId}`)).attempts[0].artifacts;
    check('The missing files say why', files.some((f) => f.state === 'UPLOAD_FAILED' && f.reasonCode === 'STORAGE_UNAVAILABLE') && !files.some((f) => f.state === 'STORED'), JSON.stringify(files.map((f) => f.state)));
    await page.goto(`/executions/${run.summary.id}`);
    await page.getByRole('heading', { name: run.summary.displayKey }).waitFor();
    await page.locator('summary').first().click();
    check('The page says so', await seen(page.getByText(/the evidence store did not answer/)));
    const old = (await must('GET', `/test-results/${(await detail(state.first)).cases[0].resultId}`)).attempts[0].artifacts.find((f) => f.state === 'STORED');
    const r = await call('GET', `/artifacts/${old.id}/download`);
    check('An older file gives a clear error meanwhile', r.status === 503, `${r.status} ${JSON.stringify(r.body)}`);
  },
  async lost(state) {
    const run = await ended(state.lost, 160);
    check('A run whose Worker died ends as error, not as failed', run.summary.status === 'ERROR' && run.summary.errorCode === 'WORKER_LOST', JSON.stringify(run.summary));
    check('Its finished result is kept', run.cases[0].status === 'PASSED' && run.cases[1].status !== 'FAILED', JSON.stringify(run.cases.map((c) => c.status)));
    const next = await ended(await start(state, [state.signIn.versionId]));
    check('The restarted Worker carries out new runs', next.summary.status === 'PASSED', JSON.stringify(next.summary));
  },
  async unread(state) {
    const id = await start(state, [state.signIn.versionId]);
    await page.goto(`/executions/${id}`);
    check('Without a Worker the run waits and says so', await seen(page.getByText(/waiting for the Browser Worker longer than usual/), 50_000));
    await page.waitForTimeout(50_000);
    const run = await detail(id);
    check('A run that nobody has read is left alone', run.summary.status === 'QUEUED', JSON.stringify(run.summary));
    await save({ ...state, unstarted: id });
  },
  async neverstarted(state) {
    await page.goto(`/executions/${state.unstarted}`);
    const at = Date.now();
    check('The page learns that the lost run ended', await seen(page.getByText(/received this run but never started it/), 100_000));
    console.log(`      ended after ${((Date.now() - at) / 1000).toFixed(0)} s`);
    const run = await detail(state.unstarted);
    check('It ends as error, and its test as skipped', run.summary.status === 'ERROR' && run.summary.errorCode === 'REQUEST_LOST' && run.cases[0].status === 'SKIPPED', JSON.stringify(run));
  },
  async afterlost(state) {
    const next = await ended(await start(state, [state.signIn.versionId]));
    check('The next run is carried out as usual', next.summary.status === 'PASSED', JSON.stringify(next.summary));
    check('The lost run stays ended', (await detail(state.unstarted)).summary.errorCode === 'REQUEST_LOST');
  },
  async kafka(state) {
    const id = await start(state, [state.signIn.versionId]);
    await page.goto(`/executions/${id}`);
    check('Without Kafka the run is saved, waits and says so', await seen(page.getByText(/Kafka cannot be reached right now/), 40_000), await page.getByRole('status').first().innerText());
    await save({ ...state, waiting: id });
  },
  async recovered(state) {
    const run = await ended(state.waiting, 90);
    check('It starts by itself when Kafka is back', run.summary.status === 'PASSED', JSON.stringify(run.summary));
  },
};

try {
  for (let i = 0; i < 120 && (await context.request.get('/api/v1/auth/me').then((r) => r.status(), () => 0)) !== 401; i++) await page.waitForTimeout(500);
  await must('POST', '/auth/login', { email: ADMIN_EMAIL, password: ADMIN_PASSWORD });
  await call('GET', '/auth/me');
  await parts[PART](PART === 'main' ? null : JSON.parse(await readFile('/out/state.json', 'utf8')));
  check('No script errors', problems.length === 0, problems.join(' | '));
} catch (e) {
  failures++;
  console.log(`FAIL  stopped early: ${e.message.split('\n').slice(0, 6).join(' ')}`);
  await page.screenshot({ path: `/out/stopped-${PART}.png`, fullPage: true });
}
await browser.close();
console.log(`      ${checks} checks, ${failures} failed`);
process.exit(failures ? 1 : 0);
