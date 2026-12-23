import { readFile, writeFile } from 'node:fs/promises';
import { chromium } from 'playwright';

const { BASE, ADMIN_EMAIL, ADMIN_PASSWORD } = process.env;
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
const seen = (locator, timeout = 10_000) => locator.waitFor({ timeout }).then(() => true, () => false);
const get = async (path) => (await page.request.get(`/api/v1${path}`)).json();
async function inspect(name) {
  await page.evaluate(await readFile('axe.js', 'utf8'));
  const found = await page.evaluate(async () => (await axe.run()).violations.map((v) => `${v.id} ${v.nodes[0].html}`.slice(0, 200)));
  check(`${name}: accessibility, with contrast`, found.length === 0, found.join(' | '));
  await page.screenshot({ path: `/out/${name.replaceAll(/\W+/g, '-')}-desktop.png`, fullPage: true });
  await page.setViewportSize({ width: 375, height: 812 });
  await page.waitForTimeout(400);
  const over = await page.evaluate(() => document.documentElement.scrollWidth - innerWidth);
  check(`${name}: fits a phone`, over <= 0, `${over}px too wide`);
  await page.screenshot({ path: `/out/${name.replaceAll(/\W+/g, '-')}-phone.png`, fullPage: true });
  await page.setViewportSize({ width: 1280, height: 900 });
}
async function discover(expected) {
  await page.getByRole('button', { name: /^Discover/ }).click();
  const start = Date.now();
  const ok = await seen(page.getByRole('status').filter({ hasText: /Running/ })) && (await seen(page.getByRole('status').filter({ hasText: expected }), 90_000));
  check(`Discovery ends with "${expected}"`, ok, await page.getByRole('status').allInnerTexts().then(String));
  console.log(`      took ${((Date.now() - start) / 1000).toFixed(1)} s`);
}
async function step(action, pageLabel, element, more = {}) {
  await button('Add step').click();
  const at = page.locator('fieldset.step').last();
  await at.getByLabel('Action').selectOption({ label: action });
  if (!element) return at.getByLabel('Path').fill(pageLabel);
  await at.getByLabel('Page', { exact: true }).selectOption({ label: pageLabel });
  await at.getByLabel('Element').locator('option', { hasText: element }).first().waitFor({ state: 'attached' });
  await at.getByLabel('Element').selectOption({ label: element });
  if (more.ref) await at.getByLabel('Value').selectOption({ label: `${more.ref} (test account)` });
}
async function save(state) {
  await button('Save draft').click();
  const article = page.locator('article', { has: page.getByRole('heading', { name: new RegExp(`^${state}`) }) });
  check(`Journey ${state} is saved as a draft`, await seen(article.getByText('Draft')), await page.locator('.error, .problem').allInnerTexts().then(String));
  await button('Approve', article).first().click();
  await button('Approve', article.getByRole('dialog')).click();
  check(`Journey ${state} is approved`, await seen(article.getByText('Approved', { exact: true })));
}

try {
  for (let i = 0; i < 90 && !(await page.request.get('/health/core').then((r) => r.ok(), () => false)); i++) await page.waitForTimeout(500);
  await page.goto('/projects/new');
  await page.getByLabel('Email').fill(ADMIN_EMAIL);
  await page.getByLabel('Password', { exact: true }).fill(ADMIN_PASSWORD);
  await button('Sign in').click();
  await page.getByLabel('Project name').fill('BuggyShop');
  await page.getByLabel('Base URL').fill('http://buggyshop:3001');
  await page.getByLabel('Allowed routes').fill('/login\n/register\n/products\n/cart\n/checkout\n/health');
  await page.getByLabel('Health check path').fill('/health');
  await page.getByLabel('Test account references').fill('QA_EMAIL=env:RG_QA_EMAIL\nQA_PASSWORD=env:RG_QA_PASSWORD');
  await button('Save project').click();
  await button('Check connection').click();
  check('The Worker reaches the shop', await seen(page.getByText(/^Reachable/), 60_000));
  await page.getByRole('link', { name: 'Application map of QA' }).click();
  check('The map starts empty', await seen(page.getByText('No elements yet', { exact: false })));
  await inspect('map empty');

  await discover('Some pages could not be read');
  const row = (route) => page.getByRole('region', { name: 'Pages' }).getByRole('row', { name: new RegExp(`^${route} `) });
  for (const route of ['/login', '/register', '/products', '/cart', '/checkout']) check(`${route} was read`, await seen(row(route).getByText('Succeeded')));
  check('/health was refused', await seen(row('/health').getByText('it is the health page', { exact: false })));
  await page.getByLabel('Search elements').fill('Trail Backpack');
  await button('Search').click();
  check('Search finds a product', await seen(page.getByRole('cell', { name: /Add Trail Backpack to cart/ }).first()));
  await page.getByRole('link', { name: 'Back to project' }).click();
  await page.getByRole('link', { name: 'Application map of QA' }).click();
  await page.getByRole('region', { name: 'Elements' }).waitFor();
  await inspect('map filled');

  await page.getByRole('link', { name: 'Add journey' }).click();
  await page.getByLabel('Name of the state').fill('signed-in');
  await page.getByLabel('Path').fill('/login');
  await step('Fill', '/login', 'textbox Email', { ref: 'QA_EMAIL' });
  await step('Fill', '/login', 'textbox Password', { ref: 'QA_PASSWORD' });
  await step('Click', '/login', 'button Sign in');
  await inspect('journey form');
  await save('signed-in');
  await page.getByRole('link', { name: 'Add journey' }).click();
  await page.getByLabel('Name of the state').fill('cart-filled');
  await page.getByLabel('Path').fill('/products');
  await step('Click', '/products', 'button Add Trail Backpack to cart');
  await step('Click', '/products', 'link Cart');
  await save('cart-filled');
  await inspect('map with journeys');

  await discover('Some pages could not be read');
  const region = page.getByRole('region', { name: 'Pages' });
  check('The signed-in state was reached', await seen(region.getByRole('row', { name: /signed-in.*Succeeded/ })), await region.innerText());
  check('The filled cart was reached', await seen(region.getByRole('row', { name: /\/cart.*cart-filled.*Succeeded/ })));
  const environment = page.url().split('/environments/')[1].split('/')[0];
  const [latest] = await get(`/environments/${environment}/discoveries`);
  const all = [];
  for (let n = 0, more = true; more; n++) {
    const part = await get(`/discoveries/${latest.summary.id}/elements?size=300&page=${n}`);
    all.push(...part.items);
    more = n + 1 < part.totalPages;
  }
  const has = (state, text) => all.some((e) => e.stateKey === state && (e.accessibleName === text || e.text === text));
  check('Sign out exists only when signed in', has('signed-in', 'Sign out') && !has('anonymous', 'Sign out'));
  check('The quantity box exists only in the filled cart', has('cart-filled', 'Quantity for Trail Backpack') && !has('anonymous', 'Quantity for Trail Backpack'));
  check('Nothing comes from the health page', !all.some((e) => e.route === '/health') && !JSON.stringify(all).includes('defects'));
  const once = all.filter((e) => e.verification === 'VERIFIED');
  console.log(`      ${all.length} elements, ${once.length} found exactly once`);
  check('Each element found once has one match and a locator', once.length > 0 && once.every((e) => e.matchCount === 1 && e.locator));
  await writeFile('/out/elements.json', JSON.stringify(all));
  await page.goto(`/projects`);
  check('No script errors', problems.length === 0, problems.join(' | '));
} catch (e) {
  failures++;
  console.log(`FAIL  stopped early: ${e.message.split('\n').slice(0, 6).join(' ')}`);
  await page.screenshot({ path: '/out/stopped.png', fullPage: true });
}
await browser.close();
console.log(`\n${checks} checks, ${failures} failed`);
process.exit(failures ? 1 : 0);
