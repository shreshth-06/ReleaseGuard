import { readFile } from 'node:fs/promises';
import { chromium } from 'playwright';

const { BASE, ADMIN_EMAIL, ADMIN_PASSWORD, PART } = process.env;
let failures = 0, checks = 0;
const check = (name, ok, detail = '') => {
  checks++;
  if (!ok) failures++;
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${ok ? '' : `: ${detail}`}`);
};
const browser = await chromium.launch();
const page = await (await browser.newContext({ viewport: { width: 1280, height: 900 }, baseURL: BASE })).newPage();
page.setDefaultTimeout(10_000);
const problems = [];
page.on('pageerror', (e) => problems.push(e.message));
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
async function signIn(path) {
  for (let i = 0; i < 120 && (await page.request.get('/api/v1/auth/me').then((r) => r.status(), () => 0)) !== 401; i++) await page.waitForTimeout(500);
  await page.goto(path);
  await page.getByLabel('Email').fill(ADMIN_EMAIL);
  await page.getByLabel('Password', { exact: true }).fill(ADMIN_PASSWORD);
  await button('Sign in').click();
}
async function generate(guidance, expected) {
  await link('Generate tests').click();
  await page.getByText(/Discovered .* elements/).waitFor();
  await page.getByLabel('How many').selectOption('3_TO_5');
  await page.getByLabel(/Guidance/).fill(guidance);
  await button('Generate tests').click();
  return (await seen(page.getByRole('heading', { name: 'Coverage' }).or(page.getByRole('region', { name: 'Coverage' })))) && seen(page.getByText(`Last generation: ${expected}.`), 30_000);
}

try {
  if (PART === 'live') {
    await signIn('/projects/new');
    await page.getByLabel('Project name').fill('BuggyShop');
    await page.getByLabel('Base URL').fill('http://buggyshop:3001');
    await page.getByLabel('Allowed routes').fill('/login');
    await page.getByLabel('Health check path').fill('/health');
    await page.getByLabel('Test account references').fill('QA_EMAIL=env:RG_QA_EMAIL\nQA_PASSWORD=env:RG_QA_PASSWORD');
    await button('Save project').click();
    await link('Application map of QA').click();
    await button('Discover pages').click();
    check('The page is discovered', await seen(page.getByRole('status').filter({ hasText: /All pages read/ }), 90_000));
    await page.goto('/requirements/new');
    await page.getByLabel('Project').selectOption({ label: 'BuggyShop' });
    await page.getByLabel('Title').fill('Sign-in page');
    await page.getByLabel('User story or description').fill('A shopper can open the sign-in page, sign in there, or find the way to register.');
    await page.getByRole('textbox', { name: 'New criterion 1' }).fill('The sign-in page shows an Email box, a Password box and a Sign in button.');
    await button('Add criterion').click();
    await page.getByRole('textbox', { name: 'New criterion 2' }).fill('The sign-in page offers a way to register for a new account.');
    await button('Save and mark ready').click();
    await link('Generate tests').click();
    check('The page names OpenAI and the cost', await seen(page.getByText(/goes to openai \(gpt-6-luna\) and can cost money/)));
    await page.getByLabel(/Negative/).uncheck();
    await page.getByLabel('How many').selectOption('3_TO_5');
    await button('Generate tests').click();
    const ended = await seen(page.getByText(/^Last generation: (Succeeded|Failed)\.$/), 160_000);
    await page.screenshot({ path: '/out/result.png', fullPage: true });
    check('The generation succeeds', ended && (await seen(page.getByText('Last generation: Succeeded.'), 1000)), await page.getByRole('region', { name: /Tests/ }).last().innerText().catch(() => ''));
    const links = await page.locator('table a').all();
    const targets = await Promise.all(links.map((l) => l.getAttribute('href')));
    for (const [i, path] of targets.filter((t) => t?.startsWith('/test-cases/')).entries()) {
      await page.goto(path);
      await page.getByRole('heading', { level: 1 }).waitFor();
      await page.waitForTimeout(500);
      await page.screenshot({ path: `/out/test-${i + 1}.png`, fullPage: true });
    }
  } else if (PART === 'openai') {
    await signIn('/requirements');
    await link('Sign in to the shop').click();
    await link('Generate tests').click();
    check('OpenAI mode is announced before anything is sent', await seen(page.getByText(/goes to openai \(gpt-6-luna\) and can cost money/)));
    await link('Cancel').click();
    check('The stand-in is asked and its answer is saved', await generate('', 'Succeeded'), await page.locator('main').innerText());
    check('A test of a provider is not called simulated', await seen(page.getByRole('row', { name: /Answer of the stand-in server.*AI$/ })));
    check('Tokens are shown', await seen(page.getByText(/1 call, 1000 input and 200 output tokens, estimated cost unknown/)));
  } else {
    await signIn('/projects/new');
    await page.getByLabel('Project name').fill('BuggyShop');
    await page.getByLabel('Base URL').fill('http://buggyshop:3001');
    await page.getByLabel('Allowed routes').fill('/login\n/register\n/products\n/cart');
    await page.getByLabel('Health check path').fill('/health');
    await page.getByLabel('Test account references').fill('QA_EMAIL=env:RG_QA_EMAIL\nQA_PASSWORD=env:RG_QA_PASSWORD');
    await button('Save project').click();
    await link('Application map of QA').click();
    await button('Discover pages').click();
    check('The pages are discovered', await seen(page.getByRole('status').filter({ hasText: /All pages read|Some pages/ }), 90_000));

    await page.goto('/requirements/new');
    await page.getByLabel('Project').selectOption({ label: 'BuggyShop' });
    await page.getByLabel('Title').fill('Sign in to the shop');
    await page.getByLabel('User story or description').fill('As a registered shopper I sign in with my email and password.');
    await page.getByRole('textbox', { name: 'New criterion 1' }).fill('The sign-in form is shown.');
    await button('Add criterion').click();
    await page.getByRole('textbox', { name: 'New criterion 2' }).fill('The page of products is shown quickly.');
    await button('Save and mark ready').click();
    check('Unclear wording is named without AI', await seen(page.getByText(/AC-02: “quickly” can mean different things/)));
    await link('Generate tests').click();
    check('Simulated mode is announced', await seen(page.getByText('Simulated mode.')));
    await inspect('generate form');
    await link('Cancel').click();
    check('Simulated tests arrive without any AI', await generate('', 'Succeeded'), await page.locator('main').innerText());
    check('They are labelled', (await page.getByRole('region', { name: 'Linked tests' }).getByText('Simulated result').count()) === 3);
    await inspect('requirement with tests');

    check('A provider failure is explained', (await generate('simulate: rate-limit', 'Failed')) && (await seen(page.getByText(/busy and asked to wait/))));
    check('A broken answer saves nothing', (await generate('simulate: invalid-schema', 'Failed')) && (await seen(page.getByText(/nothing was saved/i))));
    check('Asking twice adds no copy', (await generate('', 'Succeeded')) && (await seen(page.getByText('No new test: every proposal already exists.'))));
    check('An unknown element asks for input', (await generate('simulate: ambiguous', 'Succeeded')) && (await seen(page.getByText('Needs input'))));

    await link('Test cases').click();
    const unfinished = page.getByRole('row', { name: /Needs input/ });
    await unfinished.getByRole('link').first().click();
    check('It cannot be approved', (await seen(page.getByText('This test cannot be approved yet.'))) && (await button('Approve').count()) === 0);
    await inspect('test that needs input');
    await link('Edit').click();
    const step = page.getByRole('group', { name: /^Step/ }).last();
    await step.getByLabel('Page', { exact: true }).selectOption({ label: '/login' });
    await step.getByLabel('Element').locator('option', { hasText: 'button Sign in' }).waitFor({ state: 'attached' });
    await step.getByLabel('Element').selectOption({ label: 'button Sign in' });
    for (let n = await page.getByRole('button', { name: /^Settled/ }).count(); n > 0; n--) await page.getByRole('button', { name: /^Settled/ }).first().click();
    await inspect('test editor');
    await button('Save for review').click();
    await button('Approve').click();
    await button('Approve', page.getByRole('dialog')).click();
    check('After the edit a person can approve it', await seen(page.getByText(/^Approved$/)));
    check('An approved test can be run', await seen(link('Run')));
    check('The first version is kept', await seen(page.getByText(/^Version 1:/)) && (await seen(page.getByText(/^Version 2:/))));
    await inspect('approved test');

    await link('Test cases').click();
    await page.getByRole('checkbox').first().waitFor();
    const boxes = await page.getByRole('checkbox').all();
    check('Only waiting tests can be selected', boxes.length === 3, String(boxes.length));
    await boxes[0].check();
    await boxes[1].check();
    await inspect('test case list');
    await button('Approve 2 selected').click();
    await button('Approve 2 selected', page.getByRole('dialog')).click();
    check('Two are approved together', await seen(page.getByRole('checkbox').nth(0)) && (await page.waitForFunction(() => document.querySelectorAll('td input[type=checkbox]').length === 1).then(() => true, () => false)));
    await page.getByRole('row', { name: /Needs review/ }).getByRole('link').first().click();
    await page.getByText('Reject this version').click();
    await page.getByLabel('Reason').fill('It proves nothing new.');
    await button('Reject').click();
    check('One is rejected with a reason', await seen(page.getByText(/Rejected by .*It proves nothing new/)));

    await page.goto('/test-cases/new');
    await page.getByLabel('Project').selectOption({ label: 'BuggyShop' });
    await page.getByLabel('Requirement').selectOption({ label: 'SHOP-REQ-001: Sign in to the shop' }).catch(() => page.getByLabel('Requirement').selectOption({ index: 1 }));
    await page.getByLabel('Title').fill('Written by hand');
    await page.getByLabel('Objective').fill('Check that the cart can be opened.');
    await page.getByRole('checkbox', { name: /AC-02/ }).check();
    await page.getByRole('group', { name: 'Step 1' }).getByLabel('Path').fill('/health');
    const result = page.getByRole('group', { name: 'Expected result 1' });
    await result.getByLabel('Action').selectOption({ label: 'Expect to be on' });
    await result.getByLabel('Path').fill('/cart');
    await button('Save for review').click();
    check('The health page is refused', await seen(page.getByText(/under this environment.s allowed routes/)));
    await page.getByRole('group', { name: 'Step 1' }).getByLabel('Path').fill('/cart');
    await button('Save for review').click();
    check('A hand-written test is saved for review', await seen(button('Approve')) && (await page.getByText('Simulated result').count()) === 0);
  }
  check('No script errors', problems.length === 0, problems.join(' | '));
} catch (e) {
  failures++;
  console.log(`FAIL  stopped early: ${e.message.split('\n').slice(0, 6).join(' ')}`);
  await page.screenshot({ path: '/out/stopped.png', fullPage: true });
}
await browser.close();
console.log(`\n${checks} checks, ${failures} failed`);
process.exit(failures ? 1 : 0);
