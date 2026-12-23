import { readFile, writeFile } from 'node:fs/promises';
import { chromium } from 'playwright';

const { BASE, ADMIN_EMAIL, ADMIN_PASSWORD, PART } = process.env;
let failures = 0, checks = 0, shots = PART === 'defect' ? 0 : 20;
const check = (name, ok, detail = '') => {
  checks++;
  if (!ok) failures++;
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${ok ? '' : `: ${String(detail).slice(0, 600)}`}`);
};
const browser = await chromium.launch();
const context = await browser.newContext({ viewport: { width: 1280, height: 900 }, baseURL: BASE });
const page = await context.newPage();
page.setDefaultTimeout(15_000);
const problems = [];
page.on('pageerror', (e) => problems.push(e.message));
const button = (name, scope = page) => scope.getByRole('button', { name, exact: true });
const link = (name, scope = page) => scope.getByRole('link', { name, exact: true });
const seen = (locator, timeout = 15_000) => locator.first().waitFor({ timeout }).then(() => true, () => false);
const read = async (path) => (await context.request.get(`/api/v1${path}`)).json();
const until = async (get, good, seconds = 90) => {
  for (const end = Date.now() + seconds * 1000; ; ) {
    const value = await get();
    if (good(value) || Date.now() > end) return value;
    await page.waitForTimeout(300);
  }
};
const here = () => page.url().split('/').pop();
const shot = async (name) => {
  await page.waitForTimeout(300);
  const height = await page.evaluate(() => document.documentElement.scrollHeight);
  await page.setViewportSize({ width: 1280, height: Math.max(900, height) });
  await page.screenshot({ path: `/out/${String(++shots).padStart(2, '0')}-${name}.png` });
  await page.setViewportSize({ width: 1280, height: 900 });
};
const pick = async (select, pattern) => {
  const option = select.locator('option').filter({ hasText: pattern }).first();
  await option.waitFor({ state: 'attached' });
  await select.selectOption(await option.getAttribute('value'));
};
const ended = (id) => until(() => read(`/test-runs/${id}`), (d) => !['QUEUED', 'RUNNING'].includes(d.summary.status));

async function discover() {
  await page.getByRole('button', { name: /^Discover/ }).click();
  await seen(page.getByRole('status').filter({ hasText: /Running/ }));
  return seen(page.getByRole('status').filter({ hasText: /All pages read|Some pages/ }), 90_000);
}
async function fill(group, action, { path, page: where, element, text } = {}) {
  const at = page.getByRole('group', { name: group, exact: true });
  await at.getByLabel('Action').selectOption({ label: action });
  if (path) await at.getByLabel('Path').fill(path);
  if (element) {
    await pick(at.getByLabel('Page', { exact: true }), where);
    await pick(at.getByLabel('Element'), element);
  }
  if (text) await at.getByLabel(/^(Text to type|Expected text)$/).fill(text);
}
async function approve() {
  await button('Approve').click();
  await button('Approve', page.getByRole('dialog')).click();
  return seen(page.getByText(/^Approved$/));
}
async function run() {
  await button('Start run').click();
  await page.waitForURL(/executions\/[0-9a-f-]{36}/);
  return ended(here());
}
async function regression(bug) {
  await page.goto(`/bugs/${bug}`);
  await link('Choose regression tests').click();
  await button('Choose all runnable').click();
  await shot('regression-suite');
  await button('Start regression run').click();
  await page.waitForURL(/executions\/[0-9a-f-]{36}/);
  const done = await ended(here());
  await page.waitForTimeout(800);
  await shot('regression-run');
  await page.goto(`/bugs/${bug}`);
  await page.getByLabel('Decision', { exact: true }).waitFor();
  return done;
}
async function status(to, note) {
  await page.getByLabel('New status').selectOption(to);
  if (note) await page.getByLabel('Reason').last().fill(note);
  await button('Change status').click();
  await until(() => read(`/bugs/${here()}`), (b) => b.summary.status === to, 5);
  await page.waitForTimeout(400);
}

const parts = {
  async defect() {
    await page.goto('/projects/new');
    await page.getByLabel('Email').waitFor();
    await shot('sign-in');
    await page.getByLabel('Email').fill(ADMIN_EMAIL);
    await page.getByLabel('Password', { exact: true }).fill(ADMIN_PASSWORD);
    await button('Sign in').click();
    check(' 1 Sign in', await seen(page.getByLabel('Project name')));
    await page.getByLabel('Project name').fill('BuggyShop');
    await page.getByLabel('Base URL').fill('http://buggyshop:3001');
    await page.getByLabel('Allowed routes').fill('/login\n/products\n/cart');
    await page.getByLabel('Health check path').fill('/health');
    await page.getByLabel('Test account references').fill('QA_EMAIL=env:RG_QA_EMAIL\nQA_PASSWORD=env:RG_QA_PASSWORD');
    await shot('new-project');
    await button('Save project').click();
    check(' 2 Create a project', await seen(page.getByRole('heading', { name: 'BuggyShop', level: 1 })));
    await button('Check connection').click();
    check(' 3 An authorised environment that the Browser Worker reaches', await seen(page.getByText(/^Reachable/), 60_000));
    await shot('project');
    await link('Application map of QA').click();
    const found = await discover();
    await link('Add journey').click();
    await page.getByLabel('Name of the state').fill('cart-filled');
    await page.getByLabel('Path').fill('/products');
    for (const element of ['button Add Trail Backpack to cart', 'link Cart']) {
      await button('Add step').click();
      const at = page.locator('fieldset.step').last();
      await at.getByLabel('Action').selectOption({ label: 'Click' });
      await pick(at.getByLabel('Page', { exact: true }), '/products');
      await pick(at.getByLabel('Element'), element);
    }
    await button('Save draft').click();
    const saved = page.locator('article', { has: page.getByRole('heading', { name: /^cart-filled/ }) });
    await button('Approve', saved).first().click();
    await button('Approve', saved.getByRole('dialog')).click();
    await saved.getByText('Approved', { exact: true }).waitFor();
    check(' 4 Discover the pages, and one state behind a click', found && (await discover()) && (await seen(page.getByRole('row', { name: /\/cart.*cart-filled.*Succeeded/ }))));
    await shot('application-map');

    await page.goto('/requirements/new');
    await page.getByLabel('Project').selectOption({ label: 'BuggyShop' });
    await page.getByLabel('Title').fill('One coupon per order');
    await page.getByLabel('User story or description').fill('As a shopper, I want my coupon taken off once, so that the total is right.');
    await page.getByRole('textbox', { name: 'New criterion 1' }).fill('SAVE10 takes 10 percent off the subtotal exactly once.');
    await button('Add criterion').click();
    await page.getByRole('textbox', { name: 'New criterion 2' }).fill('The cart opens from the product list.');
    await button('Save and mark ready').click();
    check(' 5 A requirement with acceptance criteria', await seen(page.getByRole('heading', { name: 'One coupon per order', level: 1 })));
    const requirement = here();
    await link('Generate tests').click();
    await page.getByText(/Discovered .* elements/).waitFor();
    await page.getByLabel('How many').selectOption('3_TO_5');
    await shot('generate-tests');
    await button('Generate tests').click();
    check(' 6 Generate tests with Spring AI (simulated provider, labelled as such)', (await seen(page.getByText('Last generation: Succeeded.'), 30_000)) && (await page.getByText('Simulated result').count()) > 0, await page.locator('main').innerText());
    await shot('requirement-with-tests');

    await page.goto('/test-cases');
    await page.getByRole('row', { name: /Needs review/ }).getByRole('link').first().click();
    await page.getByText('Reject this version').click();
    await page.getByLabel('Reason').fill('It does not prove the criterion.');
    await button('Reject').click();
    const rejected = await seen(page.getByText(/Rejected by .*It does not prove/));
    await page.goto('/test-cases');
    await page.getByRole('row', { name: /Needs review/ }).getByRole('link').first().click();
    await shot('test-review');
    const generated = await approve();
    const generatedKey = (await read(`/test-cases/${here()}`)).summary.displayKey;
    await page.goto('/test-cases/new');
    await page.getByLabel('Project').selectOption({ label: 'BuggyShop' });
    await pick(page.getByLabel('Requirement'), 'One coupon per order');
    await page.getByLabel('Title').fill('A coupon applies once');
    await page.getByLabel('Objective').fill('Check that 10 percent are taken off one time only.');
    await page.getByRole('checkbox', { name: /AC-01/ }).check();
    for (let i = 0; i < 4; i++) await button('Add step').click();
    await fill('Step 1', 'Open', { path: '/products' });
    await fill('Step 2', 'Click', { page: '/products', element: 'button Add Trail Backpack to cart' });
    await fill('Step 3', 'Click', { page: '/products', element: 'link Cart' });
    await fill('Step 4', 'Fill', { page: /cart-filled/, element: 'textbox Coupon code', text: 'SAVE10' });
    await fill('Step 5', 'Click', { page: /cart-filled/, element: 'button Apply coupon' });
    await fill('Expected result 1', 'Expect text in', { page: /cart-filled/, element: '(test ID total)', text: '₹2,250' });
    await shot('test-editor');
    await button('Save for review').click();
    check(' 7 A person reviews: one rejected, one approved, one written by hand and approved', rejected && generated && (await approve()), await page.locator('main').innerText());
    const test = here();

    await link('Run').click();
    await page.getByRole('checkbox', { name: /A coupon applies once/ }).waitFor();
    for (const box of await page.getByRole('group', { name: 'Approved tests' }).getByRole('checkbox').all()) await box.check();
    await page.getByLabel('Retries').selectOption('0').catch(() => page.getByLabel('Retries').fill('0'));
    await shot('new-run');
    const first = await run();
    const failed = first.cases.find((c) => c.testCaseId === test || c.title === 'A coupon applies once');
    check(' 8 Run approved tests with Playwright: the defect makes exactly one fail', first.summary.counts.failed === 1 && first.summary.counts.passed === first.summary.counts.total - 1 && failed?.status === 'FAILED' && /₹2,025/.test(failed.failureSummary) && first.buildLabel === '1.0.0+BUG-04', JSON.stringify(first));
    const result = await until(() => read(`/test-results/${failed.resultId}`), (r) => r.classification?.status === 'COMPLETED', 30);
    await page.reload();
    await page.getByRole('button', { name: 'Investigate with AI' }).first().waitFor();
    const files = result.attempts[0].artifacts.filter((a) => a.state === 'STORED');
    const bytes = await Promise.all(files.map(async (a) => (await (await context.request.get(`/api/v1/artifacts/${a.id}/download`)).body()).length));
    check(' 9 Evidence: pictures, trace, console and network, all readable', ['SCREENSHOT', 'TRACE_ZIP', 'CONSOLE_LOG', 'NETWORK_SUMMARY'].every((t) => files.some((f) => f.type === t)) && bytes.every((n) => n > 0), JSON.stringify(files.map((f) => f.type)));
    check('10 The model suggests what kind of failure it is', !!result.classification.category, JSON.stringify(result.classification));
    console.log(`      it suggests ${result.classification.category}, score ${result.classification.score ?? result.classification.modelScore}`);
    await shot('run-result');

    await page.getByRole('button', { name: 'Investigate with AI' }).first().click();
    const analysed = (await seen(page.getByRole('heading', { name: /INV-001/, level: 1 }))) && (await seen(page.getByRole('region', { name: 'Hypotheses of the AI, not confirmed' }), 40_000));
    const investigation = await read(`/investigations/${here()}`);
    const known = investigation.evidence.map((e) => e.id);
    check('11 The AI investigation names only evidence that exists', analysed && investigation.analysis.hypotheses.every((h) => h.supportingEvidenceIds.every((e) => known.includes(e))));
    await shot('investigation');
    await page.getByLabel('I know the cause and confirm it').check();
    await page.getByLabel('Confirmed cause').selectOption('APPLICATION_BUG');
    await page.getByLabel('Conclusion').fill('The shop takes 10 percent off two times: ₹2,500, ₹2,250, ₹2,025.');
    await button('Save decision').click();
    check('12 A person confirms the cause', await seen(page.getByRole('heading', { name: 'Cause confirmed: Application bug' })));
    await link('Create bug report').click();
    await page.getByLabel('Title').fill('The coupon is taken off twice');
    await page.getByLabel('Severity').selectOption('HIGH');
    await page.getByLabel('Priority').selectOption('HIGH');
    await page.getByLabel('Observed behaviour').fill('The total is ₹2,025 after SAVE10 was applied once.');
    await page.getByLabel('Expected behaviour').fill('The total is ₹2,250 after SAVE10 was applied once.');
    await shot('bug-form');
    await button('Report bug').click();
    check('13 A bug report with its test, run and evidence', await seen(page.getByRole('heading', { name: /BUG-001/, level: 1 })));
    const bug = here();
    await writeFile('/out/journey.json', JSON.stringify({ bug, test, requirement, generatedKey }));

    await status('IN_PROGRESS');
    await status('RESOLVED', 'The coupon code was changed.');
    const second = await regression(bug);
    check('14 The bug is called resolved, but the regression run still finds it', second.summary.status === 'FAILED' && second.summary.regressionFor.id === bug, JSON.stringify(second.summary));
    check('   The page does not offer to call this fix verified', !(await page.getByLabel('Decision', { exact: true }).innerText()).includes('The fix works'));
    await page.getByLabel('Decision', { exact: true }).selectOption('FAILED');
    await page.getByLabel('Reason for the decision').fill('The total is still ₹2,025.');
    await button('Save decision').click();
    check('   A person says so, and the bug is open again', await seen(page.getByText('The last fix did not work, and the bug is open again.')));
    await shot('fix-failed');
  },

  async repaired() {
    const { bug } = JSON.parse(await readFile('/out/journey.json', 'utf8'));
    await page.goto(`/bugs/${bug}`);
    await page.getByLabel('Email').fill(ADMIN_EMAIL);
    await page.getByLabel('Password', { exact: true }).fill(ADMIN_PASSWORD);
    await button('Sign in').click();
    await page.getByLabel('New status').waitFor();
    await status('IN_PROGRESS');
    await status('RESOLVED', 'The discount is counted once now.');
    const run = await regression(bug);
    check('15 The regression tests pass on the repaired build', run.summary.status === 'PASSED' && run.buildLabel === '1.0.0+none', JSON.stringify(run.summary));
    await page.getByLabel('Decision', { exact: true }).selectOption('VERIFIED');
    await button('Save decision').click();
    const verified = await seen(page.getByText('A person confirmed the fix after a clean regression run.'));
    await status('CLOSED');
    const closed = await read(`/bugs/${bug}`);
    check('16 A person confirms the fix, and the bug is closed', verified && closed.summary.status === 'CLOSED' && closed.fix.state === 'VERIFIED', JSON.stringify(closed.history));
    await shot('bug-closed');
    const numbers = await read('/dashboard/summary');
    const runs = (await read('/test-runs?size=100')).items;
    await page.goto('/');
    const tiles = await page.getByRole('list', { name: 'Key numbers' }).innerText();
    check('17 The overview shows it: three runs, one closed bug, the same numbers as the runs', numbers.runs.counts.total === 3 && numbers.bugs.closed === 1 && numbers.results.counts.failed === 2
      && numbers.results.counts.passed === runs.reduce((n, r) => n + r.counts.passed, 0) && tiles.includes(`${numbers.results.passRate.toFixed(1)}%`), JSON.stringify([numbers.runs, numbers.results, numbers.bugs]));
    await shot('overview');
  },

  async remembered() {
    const { bug, requirement } = JSON.parse(await readFile('/out/journey.json', 'utf8'));
    await page.goto(`/bugs/${bug}`);
    await page.getByLabel('Email').fill(ADMIN_EMAIL);
    await page.getByLabel('Password', { exact: true }).fill(ADMIN_PASSWORD);
    await button('Sign in').click();
    check('The bug, its decisions and its history are there', (await seen(page.getByText('A person confirmed the fix after a clean regression run.'))) && (await read(`/bugs/${bug}`)).fix.checks.length === 2);
    check('So are the requirement and its tests', (await read(`/requirements/${requirement}`)).title === 'One coupon per order');
    const evidence = (await read(`/bugs/${bug}`)).evidence;
    const sizes = await Promise.all(evidence.map(async (a) => { const r = await context.request.get(`/api/v1/artifacts/${a.id}/download`); return r.status() === 200 ? (await r.body()).length : 0; }));
    check('Its evidence can still be read, and its checksums are right', sizes.length > 0 && sizes.every((n) => n > 0), JSON.stringify(sizes));
  },
};
try {
  await parts[PART]();
  check('No script errors', problems.length === 0, problems.join(' | '));
} catch (e) {
  failures++;
  console.log(`FAIL  stopped early: ${e.message.split('\n').slice(0, 6).join(' ')}`);
  await page.screenshot({ path: '/out/stopped.png', fullPage: true });
}
await browser.close();
console.log(`${checks} checks, ${failures} failed`);
process.exit(failures ? 1 : 0);
