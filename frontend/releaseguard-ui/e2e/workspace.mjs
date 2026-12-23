import { chromium } from 'playwright';

const { BASE, ADMIN_EMAIL, ADMIN_PASSWORD } = process.env;
let failures = 0, checks = 0;
const check = (name, ok, detail = '') => {
  checks++;
  if (!ok) failures++;
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${ok ? '' : `: ${detail}`}`);
};
const browser = await chromium.launch();
const problems = [];
async function open(viewport = { width: 1280, height: 850 }) {
  const context = await browser.newContext({ viewport, baseURL: BASE });
  const page = await context.newPage();
  page.setDefaultTimeout(10_000);
  page.on('pageerror', (e) => problems.push(e.message));
  page.on('console', (m) => m.type() === 'error' && !/status of 4\d\d/.test(m.text()) && problems.push(m.text()));
  return page;
}
const h1 = (page, name) => page.getByRole('heading', { level: 1, name, exact: true }).waitFor();
const button = (page, name) => page.getByRole('button', { name, exact: true });
const seen = (locator) => locator.waitFor().then(() => true, () => false);
async function signIn(page, email, password) {
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password', { exact: true }).fill(password);
  await button(page, 'Sign in').click();
}
async function inspect(page, name) {
  await page.getByText('Loading…').first().waitFor({ state: 'detached' });
  await page.evaluate(await (await import('node:fs/promises')).readFile('axe.js', 'utf8'));
  const found = await page.evaluate(async () => (await axe.run()).violations.map((v) => `${v.id} ${v.nodes[0].html}`.slice(0, 200)));
  check(`${name}: accessibility, with contrast`, found.length === 0, found.join(' | '));
  const size = page.viewportSize();
  await page.screenshot({ path: `/out/${name.replaceAll(/\W+/g, '-')}-desktop.png`, fullPage: true });
  await page.setViewportSize({ width: 375, height: 812 });
  await page.waitForTimeout(400);
  const over = await page.evaluate(() => document.documentElement.scrollWidth - innerWidth);
  check(`${name}: fits a phone`, over <= 0, `${over}px too wide`);
  await page.screenshot({ path: `/out/${name.replaceAll(/\W+/g, '-')}-phone.png`, fullPage: true });
  await page.setViewportSize(size);
}

try {
  const page = await open();
  for (let i = 0; i < 90; i++) {
    if (await page.request.get('/health/core').then((r) => r.ok(), () => false)) break;
    await page.waitForTimeout(500);
  }

  await page.goto('/projects');
  check('AT-01 protected page asks for sign-in', await seen(page.getByRole('heading', { name: 'Sign in to ReleaseGuard' })));
  await inspect(page, 'sign in');
  await signIn(page, ADMIN_EMAIL, 'not-the-password');
  check('AT-01 wrong password gives a general message', await seen(page.getByText('Incorrect email or password.')));
  await signIn(page, ADMIN_EMAIL, ADMIN_PASSWORD);
  await h1(page, 'Projects');
  check('AT-01 sign-in opens the requested page', await seen(page.getByText('No projects yet')));
  const visible = await page.evaluate(() => document.cookie + JSON.stringify(localStorage) + JSON.stringify(sessionStorage));
  check('Scripts cannot see the session', !visible.includes('RG_SESSION'));
  await inspect(page, 'projects empty');

  await page.getByRole('link', { name: 'New project' }).click();
  await page.getByLabel('Project name').fill('BuggyShop');
  await page.getByLabel('Description').fill('Demo shop for checkout testing');
  await page.getByLabel('Allowed routes').fill('/login\n/register\n/products\n/cart\n/checkout');
  await page.getByLabel('Health check path').fill('/health');
  await page.getByLabel('Test account references').fill('QA_PASSWORD=env:RG_QA_PASSWORD');
  for (const [url, text] of [['http://169.254.169.254', 'Use a host name, not an IP address.'], ['http://localhost:3000', 'not approved for testing'],
    ['http://me:secret@buggyshop:3001', 'Remove the user name or password'], ['javascript:alert(1)', 'starts with http:// or https://']]) {
    await page.getByLabel('Base URL').fill(url);
    await button(page, 'Save project').click();
    check(`AT-03 ${url} refused at its field`, await seen(page.locator('.error', { hasText: text })));
  }
  await inspect(page, 'project form with an error');
  await page.getByLabel('Base URL').fill('http://buggyshop:3001');
  await button(page, 'Save project').click();
  await h1(page, 'BuggyShop');
  check('AT-02 project is created with its environment', await seen(page.getByText('http://buggyshop:3001')));
  check('Creation is in the audit trail', await seen(page.getByText('Project created')));
  await page.getByRole('link', { name: 'Edit QA environment' }).click();
  await page.getByLabel('Allowed routes').fill('/login\n/products\n/cart\n/checkout');
  await inspect(page, 'environment form');
  await button(page, 'Save environment').click();
  await h1(page, 'BuggyShop');
  check('Environment change makes configuration version 2', await seen(page.locator('dt:has-text("Configuration version") + dd', { hasText: '2' })));

  await page.getByRole('link', { name: 'New requirement' }).click();
  await page.getByLabel('Title').fill('Checkout discount calculation');
  await page.getByLabel('User story or description').fill('As a customer, I want a valid coupon to be applied once so that the checkout total is correct.');
  await button(page, 'Save draft').click();
  check('AT-05 no criterion, no save', (await seen(page.locator('.error', { hasText: 'This is required.' }))) && page.url().includes('/requirements/new'));
  await page.getByLabel('New criterion 1').fill('A valid SAVE10 coupon applies a 10 percent discount once.');
  await button(page, 'Add criterion').click();
  await page.keyboard.type('The final total equals subtotal minus the single discount.');
  await page.getByLabel('Tags').fill('Checkout, Coupon');
  await inspect(page, 'requirement form');
  await button(page, 'Save draft').click();
  await h1(page, 'Checkout discount calculation');
  check('AT-04 requirement is saved as a draft with stable IDs', (await seen(page.getByText('BUGGYSHOP-REQ-001').first())) && (await seen(page.getByText('AC-02').first())));
  await button(page, 'Mark ready').click();
  check('Ready for generation', await seen(page.getByRole('link', { name: 'Generate tests' })));
  await page.getByRole('link', { name: 'Edit', exact: true }).click();
  await button(page, 'Remove AC-01').click();
  await button(page, 'Add criterion').click();
  await page.keyboard.type('An invalid coupon shows an error.');
  await button(page, 'Save draft').click();
  check('An edit returns to draft; AC-01 is not reused', (await seen(button(page, 'Mark ready'))) && (await seen(page.getByText('AC-03').first())));
  await page.getByText('Revision 1:').click();
  check('Revision 1 still shows AC-01', await seen(page.locator('details[open]').getByText('AC-01')));
  await inspect(page, 'requirement detail');
  await page.getByRole('link', { name: 'Requirements', exact: true }).click();
  await page.getByRole('searchbox').fill('req-001');
  await page.keyboard.press('Enter');
  check('Search finds it by ID', await seen(page.getByRole('link', { name: 'Checkout discount calculation' })));
  await inspect(page, 'requirements');

  await page.getByRole('link', { name: 'Projects', exact: true }).click();
  await page.getByRole('link', { name: 'BuggyShop' }).click();
  await button(page, 'Archive').focus();
  await page.keyboard.press('Enter');
  check('Dialog takes the focus', await page.evaluate(() => document.querySelector('dialog[open]').contains(document.activeElement)));
  await page.keyboard.press('Escape');
  check('Escape closes it and returns the focus', (await page.locator('dialog[open]').count()) === 0 && (await page.evaluate(() => document.activeElement.textContent)) === 'Archive');
  await inspect(page, 'project detail');

  const stale = await page.context().newPage();
  for (const p of [page, stale]) {
    await p.goto(page.url().replace(/\/edit$/, '') + '/edit');
    await p.getByLabel('Description').waitFor();
  }
  await page.getByLabel('Description').fill('Saved first');
  await button(page, 'Save project').click();
  await h1(page, 'BuggyShop');
  await stale.getByLabel('Description').fill('Saved second');
  await button(stale, 'Save project').click();
  await stale.getByRole('button', { name: /Load the latest version/ }).click();
  await stale.waitForFunction(() => document.querySelector('[name=description]')?.value === 'Saved first').then(() => check('A stale edit cannot overwrite', true), () => check('A stale edit cannot overwrite', false));
  await stale.close();

  await page.getByRole('link', { name: 'Settings' }).click();
  await inspect(page, 'settings');
  await page.getByRole('link', { name: 'Members' }).click();
  await page.getByLabel('Email').fill('viewer@releaseguard.example');
  await page.getByLabel('Name', { exact: true }).fill('Vera Viewer');
  await page.getByLabel('Role', { exact: true }).selectOption('VIEWER');
  await button(page, 'Add member').click();
  const temporary = await page.locator('.notice code').textContent();
  await button(page, 'Hide').click();
  await inspect(page, 'members');
  const viewer = await open();
  await viewer.goto('/projects');
  await signIn(viewer, 'viewer@releaseguard.example', temporary);
  await h1(viewer, 'Choose your own password');
  await viewer.getByLabel('Temporary password').fill(temporary);
  await viewer.getByLabel('New password', { exact: true }).fill('viewer-password-1');
  await viewer.getByLabel('New password again').fill('viewer-password-1');
  await button(viewer, 'Save password').click();
  await h1(viewer, 'Projects');
  check('AT-02 viewer has no New project button', (await viewer.getByRole('link', { name: 'New project' }).count()) === 0);
  await viewer.getByRole('link', { name: 'BuggyShop' }).click();
  check('Viewer does not see the address', await seen(viewer.getByText('Hidden for viewers')));
  const forced = await viewer.evaluate(async () => {
    const token = /XSRF-TOKEN=([^;]*)/.exec(document.cookie)[1];
    const id = location.pathname.split('/')[2];
    return (await fetch(`/api/v1/projects/${id}/archive`, { method: 'POST', headers: { 'X-XSRF-TOKEN': token } })).status;
  });
  check('AT-02 the server refuses a viewer who skips the page', forced === 403, forced);
  await inspect(viewer, 'project as viewer');
  await page.locator('tr', { hasText: 'Vera Viewer' }).getByRole('button', { name: 'Remove access' }).click();
  await page.locator('dialog[open]').getByRole('button', { name: 'Remove access' }).click();
  await page.getByText('Vera Viewer is saved.').waitFor();
  await viewer.getByRole('link', { name: 'Requirements', exact: true }).click();
  check('Removed access ends the open session', await seen(viewer.getByText('Your session ended.')));

  await page.getByRole('link', { name: 'Audit trail' }).click();
  check('Audit trail lists the removal', await seen(page.getByText('status: ACTIVE → REVOKED')));
  check('Audit trail shows who signed in', await seen(page.locator('.activity li', { hasText: 'Signed in by Vera Viewer' })));
  check('Audit trail never shows the temporary password', !(await page.content()).includes(temporary));
  await inspect(page, 'audit trail');

  await button(page, 'Sign out').click();
  await h1(page, 'Sign in to ReleaseGuard');
  await page.goBack();
  check('Back after signing out shows nothing', (await seen(page.getByRole('heading', { name: 'Sign in to ReleaseGuard' }))) && !(await page.content()).includes('Vera'));
  check('No script or content-policy errors', problems.length === 0, problems.join(' | '));
} catch (e) {
  failures++;
  console.log(`FAIL  stopped early: ${e.message.split('\n').slice(0, 4).join(' ')}`);
  for (const c of browser.contexts()) for (const p of c.pages()) await p.screenshot({ path: `/out/stopped-${Date.now()}.png`, fullPage: true });
}
await browser.close();
console.log(`\n${checks} checks, ${failures} failed`);
process.exit(failures ? 1 : 0);
