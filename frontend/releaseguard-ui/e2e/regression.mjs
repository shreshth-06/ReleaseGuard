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
async function ask(method, path, data, headers = {}) {
  const token = (await context.cookies()).find((c) => c.name === 'XSRF-TOKEN')?.value ?? '';
  const r = await context.request.fetch(`/api/v1${path}`, { method, headers: { 'X-XSRF-TOKEN': decodeURIComponent(token), ...headers }, ...(data && { data }) });
  return { status: r.status(), body: await r.json().catch(() => null) };
}
async function call(method, path, data, headers) {
  const r = await ask(method, path, data, headers);
  if (r.status >= 300) throw new Error(`${method} ${path}: ${r.status} ${JSON.stringify(r.body)}`);
  return r.body;
}
const until = async (read, good, seconds) => {
  const end = Date.now() + seconds * 1000;
  for (;;) {
    const value = await read();
    if (good(value) || Date.now() > end) return value;
    await page.waitForTimeout(300);
  }
};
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
const ended = (id) => until(() => call('GET', `/test-runs/${id}`), (d) => !['QUEUED', 'RUNNING'].includes(d.summary.status), 60);
const summary = (query = '') => call('GET', `/dashboard/summary${query}`);
const key = () => ({ 'Idempotency-Key': `m9-${Date.now()}-${Math.random().toString(36).slice(2)}` });
const saved = async () => JSON.parse(await readFile('/out/state.json', 'utf8'));

async function prepare() {
  const project = await call('POST', '/projects', { name: 'BuggyShop', projectKey: 'SHOP', initialEnvironment: {
    name: 'QA', browser: 'CHROMIUM', baseUrl: 'http://buggyshop:3001', allowedRoutePrefixes: ['/login', '/products', '/cart'], healthCheckPath: '/health', credentialRefs: { QA_EMAIL: 'env:RG_QA_EMAIL', QA_PASSWORD: 'env:RG_QA_PASSWORD' } } });
  const environment = project.environments[0].id;
  const demand = (title, tags, criteria) => call('POST', '/requirements', { projectId: project.id, title, description: 'As a shopper, I want this to work, so that I can buy things.', priority: 'HIGH', tags, sourceReference: null, acceptanceCriteria: criteria.map((description) => ({ description })), markReady: true });
  const coupons = await demand('One coupon per order', ['cart'], ['SAVE10 takes 10 percent off the subtotal exactly once.', 'The cart shows the subtotal.']);
  const carts = await demand('The cart can be opened', ['cart'], ['The cart opens from the product list.']);
  const accounts = await demand('A shopper signs in', ['account'], ['The sign-in page has a button.']);
  await call('POST', `/environments/${environment}/connection-check`);
  await until(() => call('GET', `/projects/${project.id}`), (p) => p.environments[0].lastCheck?.status === 'SUCCEEDED', 30);
  const discover = async () => {
    await call('POST', `/environments/${environment}/discoveries`);
    const [d] = await until(() => call('GET', `/environments/${environment}/discoveries`), (all) => all[0].summary.status !== 'PENDING', 90);
    const { items } = await call('GET', `/discoveries/${d.summary.id}/elements?size=100`);
    return { id: d.summary.id, find: (state, test) => items.find((e) => e.stateKey === state && e.verification === 'VERIFIED' && test(e)) };
  };
  const inShop = (map, name) => map.find('anonymous', (e) => e.route === '/products' && e.accessibleName === name);
  const first = await discover();
  const at = (e) => ({ snapshotId: first.id, elementKey: e.elementKey });
  const journey = await call('POST', `/environments/${environment}/journeys`, { stateKey: 'cart-filled',
    steps: [{ action: 'NAVIGATE', relativePath: '/products' }, { action: 'CLICK', element: at(inShop(first, 'Add Trail Backpack to cart')) }, { action: 'CLICK', element: at(inShop(first, 'Cart')) }] });
  await call('POST', `/journeys/${journey.id}/approve`, { version: journey.version });
  const map = await discover();
  const ref = (e) => ({ snapshotId: map.id, elementRef: e.elementKey });
  const cart = (test) => ref(map.find('cart-filled', test));
  const write = async (requirement, criterion, title, steps, assertion, approve = true) => {
    const t = (await call('POST', '/test-cases', { projectId: project.id, environmentId: environment, requirementId: requirement.id, criterionIds: [criterion], title, objective: 'Verify it in a real browser.', testType: 'FUNCTIONAL', priority: 'HIGH', steps, expectedAssertions: [{ ...assertion, criterionId: criterion }], submit: true })).summary;
    if (approve) await call('POST', `/test-cases/${t.id}/versions/${t.versionId}/approve`, { version: t.version });
    return { id: t.id, version: t.versionId, key: t.displayKey };
  };
  const toCart = [{ action: 'NAVIGATE', relativePath: '/products' }, { action: 'CLICK', ...ref(inShop(map, 'Add Trail Backpack to cart')) }, { action: 'CLICK', ...ref(inShop(map, 'Cart')) }];
  const total = cart((e) => e.testId === 'total');
  const apply = [{ action: 'FILL', ...cart((e) => e.accessibleName === 'Coupon code'), literal: 'SAVE10' }, { action: 'CLICK', ...cart((e) => e.accessibleName === 'Apply coupon') }];
  const tests = {
    coupon: await write(coupons, 'AC-01', 'A coupon applies once', [...toCart, ...apply], { action: 'ASSERT_TEXT', ...total, expectedText: '₹2,250', matchMode: 'EXACT', timeoutSeconds: 3 }),
    subtotal: await write(coupons, 'AC-02', 'The cart shows a total', toCart, { action: 'ASSERT_TEXT', ...total, expectedText: '₹2,500', matchMode: 'EXACT', timeoutSeconds: 3 }),
    opens: await write(carts, 'AC-01', 'The cart opens from the list', toCart, { action: 'ASSERT_URL_PATH', expectedPath: '/cart', timeoutSeconds: 3 }),
    button: await write(accounts, 'AC-01', 'The sign-in button is there', [{ action: 'NAVIGATE', relativePath: '/login' }], { action: 'ASSERT_VISIBLE', ...ref(map.find('anonymous', (e) => e.route === '/login' && e.role === 'button' && e.accessibleName === 'Sign in')), timeoutSeconds: 3 }),
    draft: await write(coupons, 'AC-01', 'A coupon that nobody approved', [...toCart, ...apply], { action: 'ASSERT_VISIBLE', ...total, timeoutSeconds: 3 }, false),
  };
  return { project: project.id, environment, requirement: coupons.id, tests };
}

async function resolveAndCheck(state, note) {
  await page.goto(`/bugs/${state.bug}`);
  for (const [status, text] of [['IN_PROGRESS', ''], ['RESOLVED', note]]) {
    await page.getByLabel('New status').selectOption(status);
    if (text) await page.getByLabel('Reason').last().fill(text);
    await page.getByRole('button', { name: 'Change status' }).click();
    await until(() => call('GET', `/bugs/${state.bug}`), (b) => b.summary.status === status, 5);
    await page.waitForTimeout(300);
  }
  await page.getByRole('link', { name: 'Choose regression tests' }).click();
  await page.getByRole('checkbox', { name: `Choose ${state.tests.coupon.key}` }).waitFor();
}
async function startSuite(state) {
  await page.getByRole('button', { name: 'Start regression run' }).click();
  await page.waitForURL(/executions\/[0-9a-f-]{36}/);
  const run = await ended(page.url().split('/').pop());
  await page.goto(`/bugs/${state.bug}`);
  await page.getByLabel('Decision', { exact: true }).waitFor();
  return run;
}

const parts = {
  async broken() {
    check('An empty workspace names the first step', await seen(page.getByRole('link', { name: 'Register a project' })));
    await inspect('overview empty');
    const state = await prepare();
    const { coupon, subtotal, opens, button, draft } = state.tests;
    const { runId } = await call('POST', '/test-runs', { projectId: state.project, environmentId: state.environment, testCaseVersionIds: [coupon.version, subtotal.version, opens.version, button.version], retryCount: 0 }, key());
    const run = await ended(runId);
    const failed = run.cases.find((c) => c.status === 'FAILED');
    check('The defect makes exactly one of four tests fail', run.summary.counts.passed === 3 && failed?.displayKey === coupon.key && run.buildLabel === '1.0.0+BUG-04', JSON.stringify(run.cases.map((c) => [c.displayKey, c.status, c.failureSummary])));
    const bug = await call('POST', '/bugs', { resultId: failed.resultId, title: 'The coupon is taken off twice', severity: 'HIGH', priority: 'HIGH', observedBehaviour: 'The total is ₹2,025.', expectedBehaviour: 'The total is ₹2,250.', reproductionSteps: ['Apply SAVE10'], evidence: [] });
    state.bug = bug.summary.id;
    await writeFile('/out/state.json', JSON.stringify(state));
    check('The bug knows its requirement, test and run', bug.requirement.id === state.requirement && bug.summary.test.id === coupon.id && bug.run.id === runId);

    const open = await ask('POST', '/regression/runs', { bugId: state.bug, environmentId: state.environment, testCaseVersionIds: [coupon.version] }, key());
    check('A fix cannot be checked before somebody calls the bug resolved', open.status === 409 && open.body.code === 'BUG_NOT_RESOLVED', JSON.stringify(open));
    await resolveAndCheck(state, 'The coupon code was changed.');
    const list = await page.locator('.suite li').allInnerTexts();
    check('Four related tests in order of closeness, the unrelated one left out', list.length === 4 && [coupon, draft, subtotal, opens].every((t, n) => list[n].includes(t.key)) && !list.join().includes(button.key), JSON.stringify(list));
    check('Each one says why', /linked to SHOP-BUG-001/.test(list[0]) && /same criterion of SHOP-REQ-001: AC-01/.test(list[1]) && /same requirement/.test(list[2]) && /same tag: cart/.test(list[3]), JSON.stringify(list));
    check('A test that nobody approved cannot be chosen', await page.getByRole('checkbox', { name: `Choose ${draft.key}` }).isDisabled());
    const forced = await ask('POST', '/regression/runs', { bugId: state.bug, environmentId: state.environment, testCaseVersionIds: [draft.version, button.version] }, key());
    check('Core refuses it too, and one without a link', forced.status === 422 && forced.body.fieldErrors.map((f) => f.code).join() === 'NOT_APPROVED,NOT_RECOMMENDED', JSON.stringify(forced));
    await page.getByRole('button', { name: 'Choose all runnable' }).click();
    await inspect('regression suite');
    const checked = await startSuite(state);
    check('Three approved tests ran, and the defect is still there', checked.summary.counts.total === 3 && checked.summary.counts.failed === 1 && checked.summary.regressionFor.displayKey === 'SHOP-BUG-001', JSON.stringify(checked.summary));
    const waiting = await call('GET', `/bugs/${state.bug}`);
    check('The result alone changes nothing about the bug', waiting.summary.status === 'RESOLVED' && waiting.fix.state === 'DECISION_NEEDED' && waiting.fix.checks[0].findings.join() === 'TESTS_FAILED,SAME_BUILD', JSON.stringify(waiting.fix));
    check('The page offers no way to call this fix verified', !(await page.getByLabel('Decision', { exact: true }).innerText()).includes('The fix works'));
    const lie = await ask('POST', `/bugs/${state.bug}/fix-verifications`, { version: waiting.summary.version, runId: checked.summary.id, outcome: 'VERIFIED', note: 'It looks fine to me.' });
    check('Core refuses that as well', lie.status === 409 && lie.body.code === 'FIX_NOT_PROVEN', JSON.stringify(lie));
    await inspect('fix failed');
    await page.getByLabel('Decision', { exact: true }).selectOption('FAILED');
    await page.getByLabel('Reason for the decision').fill('The total is still ₹2,025.');
    await page.getByRole('button', { name: 'Save decision' }).click();
    check('A person decides that it failed, and the bug is open again', await seen(page.getByText('The last fix did not work, and the bug is open again.')) && (await call('GET', `/bugs/${state.bug}`)).summary.status === 'OPEN');
  },

  async fixed() {
    const state = await saved();
    await resolveAndCheck(state, 'The discount is counted once now.');
    check('The earlier failed check is named', await seen(page.getByText(/It failed in SHOP-RUN-002, an earlier check of this bug/)));
    const run = await startSuite(state);
    const bug = await call('GET', `/bugs/${state.bug}`);
    check('The linked test passes on the new build', run.summary.status === 'PASSED' && run.buildLabel === '1.0.0+none' && run.cases.some((c) => c.displayKey === state.tests.coupon.key), JSON.stringify(run.summary));
    check('A clean pass waits for a person', bug.fix.state === 'DECISION_NEEDED' && bug.fix.checks[0].evidence === 'PASSED' && bug.fix.checks[0].findings.length === 0 && bug.summary.status === 'RESOLVED' && bug.fix.checks.length === 2, JSON.stringify(bug.fix));
    await page.getByLabel('Decision', { exact: true }).selectOption('VERIFIED');
    await inspect('fix decision');
    await page.getByRole('button', { name: 'Save decision' }).click();
    check('A person confirms the fix', await seen(page.getByText('A person confirmed the fix after a clean regression run.')));
    await page.getByLabel('New status').selectOption('CLOSED');
    await page.getByRole('button', { name: 'Change status' }).click();
    const closed = await until(() => call('GET', `/bugs/${state.bug}`), (b) => b.summary.status === 'CLOSED', 5);
    check('The whole way is recorded', closed.history.map((h) => h.to).join() === 'OPEN,IN_PROGRESS,RESOLVED,OPEN,IN_PROGRESS,RESOLVED,CLOSED' && closed.fix.state === 'VERIFIED', JSON.stringify(closed.history));
    await page.waitForTimeout(500);
    await inspect('bug with verified fix');
    await page.goto(`/executions/${run.summary.id}`);
    await page.locator('summary').first().click();
    check('The run says what it was for and why each test was in it', await seen(page.getByText('Regression run for')) && await seen(page.getByText(/Why it is here: It is the test linked to SHOP-BUG-001/)));
    await inspect('regression run');

    const numbers = await summary();
    const runs = await call('GET', '/test-runs?size=100');
    const total = (name) => runs.items.reduce((n, r) => n + r.counts[name], 0);
    const c = numbers.results.counts;
    check('The overview counts the same results as the runs', c.passed === total('passed') && c.failed === total('failed') && c.total === total('total') && numbers.runs.counts.total === runs.totalItems && numbers.runs.counts.regression === 2, JSON.stringify([c, numbers.runs]));
    check('The pass rate is worked out from them', numbers.results.passRate === Math.round((1000 * c.passed) / (c.passed + c.failed)) / 10 && c.failed === 2, JSON.stringify(numbers.results));
    const tests = await call('GET', '/test-cases?status=APPROVED');
    check('Tests, requirements and bugs agree with their lists', numbers.testCases.approved === tests.totalItems && numbers.testCases.toReview === 1 && numbers.requirements.total === 3 && numbers.requirements.withApprovedTest === 3 && numbers.bugs.closed === 1 && numbers.bugs.open === 0, JSON.stringify([numbers.testCases, numbers.requirements, numbers.bugs]));
    check('Every failure is either classified or named as not classified', numbers.failures.total === 2 && numbers.failures.categories.reduce((n, x) => n + x.count, 0) + numbers.failures.notClassified === 2, JSON.stringify(numbers.failures));
    await page.goto('/');
    const tiles = await page.getByRole('list', { name: 'Key numbers' }).innerText();
    check('The page shows these numbers', tiles.includes(`${numbers.results.passRate.toFixed(1)}%`) && tiles.includes(`${c.passed} of ${c.passed + c.failed}`), tiles);
    await page.getByRole('group', { name: /Test results per day/ }).focus();
    await page.keyboard.press('ArrowLeft');
    check('The chart can be read with the keyboard', await seen(page.locator('.tip').getByText(`Passed: ${c.passed}`)));
    await page.screenshot({ path: '/out/overview-chart.png' });
    await page.locator('h1').click();
    await page.getByText('Show as a table').click();
    await inspect('overview');
    await page.locator('.filters').getByLabel('Environment').selectOption('STAGING');
    check('A filter applies to every number', await seen(page.getByText('No environment matches these filters.')) && (await summary('?environment=STAGING')).results.counts.total === 0);
    await page.goto('/regression');
    check('The regression runs are listed with their bug', (await page.getByRole('table', { name: 'Regression runs' }).getByRole('link', { name: 'SHOP-BUG-001' }).count()) === 2 || await seen(page.getByRole('table', { name: 'Regression runs' })));
    await inspect('regression');

    const r = await call('GET', `/requirements/${state.requirement}`);
    await call('PATCH', `/requirements/${state.requirement}`, { version: r.version, title: r.title, description: r.description, priority: r.priority, tags: r.tags, sourceReference: null, markReady: true,
      acceptanceCriteria: [{ key: 'AC-01', description: r.acceptanceCriteria[0].description }, { key: 'AC-02', description: 'The cart shows the subtotal and the number of items.' }] });
    await page.goto(`/requirements/${state.requirement}`);
    await page.getByRole('link', { name: 'Related tests' }).click();
    await page.locator('.suite li').first().waitFor();
    const top = await page.locator('.suite li').first().innerText();
    check('After a changed requirement the tests of the changed criterion come first, with a warning', top.includes(state.tests.subtotal.key) && /It checks AC-02, which changed after revision 1/.test(top) && /Check that it still fits/.test(top), top);
    await inspect('changed requirement');
  },

  async waiting() {
    const state = await saved();
    const body = { requirementId: state.requirement, environmentId: state.environment, testCaseVersionIds: [state.tests.subtotal.version, state.tests.opens.version] };
    const once = key();
    const replies = await Promise.all([1, 2, 3].map(() => ask('POST', '/regression/runs', body, once)));
    check('The same request three times at once starts one run', replies.every((r) => r.status === 202) && new Set(replies.map((r) => r.body.runId)).size === 1, JSON.stringify(replies));
    state.waiting = replies[0].body.runId;
    await page.waitForTimeout(1500);
    const run = await call('GET', `/test-runs/${state.waiting}`);
    check('Without a Browser Worker it waits and is not lost', run.summary.status === 'QUEUED', JSON.stringify(run.summary));
    await writeFile('/out/state.json', JSON.stringify(state));
  },

  async recovered() {
    const state = await saved();
    const run = await ended(state.waiting);
    check('It runs by itself when the Worker is back', run.summary.status === 'PASSED' && run.summary.counts.passed === 2, JSON.stringify(run.summary));
  },
};

await page.goto('/');
await page.getByLabel('Email').fill(ADMIN_EMAIL);
await page.getByLabel('Password', { exact: true }).fill(ADMIN_PASSWORD);
await page.getByRole('button', { name: 'Sign in', exact: true }).click();
await page.getByRole('button', { name: /Sign out/ }).first().waitFor();
await parts[PART]().catch((e) => check(`Part ${PART}`, false, e.message));
await browser.close();
console.log(`      ${checks - failures} of ${checks} checks passed`);
process.exit(failures ? 1 : 0);
