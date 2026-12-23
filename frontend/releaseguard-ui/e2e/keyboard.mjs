import { chromium } from 'playwright';

const { BASE, ADMIN_EMAIL, ADMIN_PASSWORD } = process.env;
let failures = 0, checks = 0;
const check = (name, ok, detail = '') => {
  checks++;
  if (!ok) failures++;
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${ok ? '' : `: ${detail}`}`);
};
const browser = await chromium.launch();
const context = await browser.newContext({ viewport: { width: 1280, height: 850 }, baseURL: BASE });
const page = await context.newPage();
page.setDefaultTimeout(10_000);
const key = (k) => page.keyboard.press(k);
const type = (t) => page.keyboard.type(t);
const h1 = (name) => page.getByRole('heading', { level: 1, name, exact: true }).waitFor();
const focused = () => page.evaluate(() => {
  const e = document.activeElement;
  const name = (e.getAttribute('aria-label') ?? e.labels?.[0]?.textContent ?? e.textContent ?? '').replace(' (optional)', '').trim().slice(0, 60);
  const s = getComputedStyle(e), r = e.getBoundingClientRect();
  return { tag: e.tagName, name, value: e.value, invalid: e.getAttribute('aria-invalid') === 'true', describedBy: e.getAttribute('aria-describedby'),
    marked: s.outlineStyle !== 'none' && parseFloat(s.outlineWidth) >= 2,
    onScreen: r.width > 0 && r.right > 0 && r.left < innerWidth && r.bottom > 0 && r.top < innerHeight, inDialog: !!e.closest('dialog[open]') };
});
async function tabTo(name, press = 'Tab') {
  for (let i = 0; i < 90; i++) {
    if ((await focused()).name === name) return;
    await key(press);
  }
  throw new Error(`the keyboard cannot reach "${name}"`);
}
async function fill(name, text) {
  await tabTo(name);
  await key('ControlOrMeta+a');
  await type(text);
}
async function walk(name) {
  await page.getByText('Loading…').first().waitFor({ state: 'detached' });
  await page.reload();
  await page.getByRole('heading', { level: 1 }).waitFor();
  await page.getByText('Loading…').first().waitFor({ state: 'detached' });
  await page.waitForTimeout(300);
  const expected = await page.evaluate(() => {
    const all = [...document.querySelectorAll('a[href],button,input,select,textarea,summary,[tabindex="0"]')]
      .filter((e) => !e.matches(':disabled') && e.checkVisibility({ visibilityProperty: true }));
    window.stops = all;
    return all.length;
  });
  const order = [], unmarked = [], hidden = [];
  for (let i = 0; i < expected * 4 + 5; i++) {
    await key('Tab');
    const at = await page.evaluate(() => window.stops.indexOf(document.activeElement));
    if (at < 0 || (at === 0 && order.length)) break;
    const f = await focused();
    if (!f.marked) unmarked.push(f.name);
    if (!f.onScreen) hidden.push(f.name);
    if (order.at(-1) !== at) order.push(at);
  }
  const missed = await page.evaluate((seen) => window.stops.filter((_, i) => !seen.includes(i)).map((e) => e.textContent || e.name), order);
  check(`${name}: Tab reaches all ${expected} controls`, missed.length === 0, `missed ${missed}`);
  check(`${name}: in reading order`, order.every((n, i) => i === 0 || n > order[i - 1]), order.join());
  check(`${name}: focus is always visible`, !unmarked.length && !hidden.length, `no mark: ${unmarked}; off screen: ${hidden}`);
}
const focusKept = async (name) => { await page.waitForTimeout(300); const f = await focused(); check(name, f.tag !== 'BODY', 'the focus was lost'); };

try {
  await page.goto('/projects');
  await h1('Sign in to ReleaseGuard');
  await walk('Sign-in');
  await page.reload();
  await h1('Sign in to ReleaseGuard');
  await tabTo('Sign in');
  await key('Enter');
  await page.locator('.error').first().waitFor();
  let f = await focused();
  check('Sign-in: an empty form moves the focus to Email and links its message', f.name === 'Email' && f.invalid && !!f.describedBy, JSON.stringify(f));
  await type(ADMIN_EMAIL);
  await fill('Password', 'wrong-password');
  await key('Enter');
  await page.locator('.problem').waitFor();
  await page.waitForTimeout(100);
  check('Sign-in: a refusal takes the focus and is announced', await page.evaluate(() => document.activeElement.matches('.problem[role=alert]')));
  await fill('Password', ADMIN_PASSWORD);
  await tabTo('Show password');
  await key('Space');
  check('Sign-in: Space shows the password', (await page.locator('[name=password]').getAttribute('type')) === 'text');
  await tabTo('Password', 'Shift+Tab');
  await key('Enter');
  await h1('Projects');
  await focusKept('Sign-in: the focus moves into the opened page');

  await page.goto('/settings');
  await h1('Settings');
  await walk('Workspace settings');
  await page.reload();
  await h1('Settings');
  await key('Tab');
  check('Skip link comes first', (await focused()).name === 'Skip to content');
  await key('Enter');
  await key('Tab');
  check('Skip link jumps past the navigation', (await focused()).name === 'General', (await focused()).name);
  await fill('Workspace name', 'My workspace');
  await fill('Step time limit, in seconds', '99');
  await key('Enter');
  await page.locator('.error').waitFor();
  f = await focused();
  check('Workspace: a mistake takes the focus', f.name.startsWith('Step time limit') && f.invalid, JSON.stringify(f));
  await fill('Step time limit, in seconds', '20');
  await tabTo('Save settings');
  await key('Enter');
  await page.getByText('Saved.').waitFor();
  await focusKept('Workspace: the focus stays after saving');
  await page.goto('/settings/members');
  await page.getByRole('heading', { name: 'Add a member' }).waitFor();
  await fill('Email', 'keyboard@releaseguard.example');
  await fill('Name', 'Kay Board');
  await tabTo('Role');
  await type('Dev');
  check('Workspace: a list is chosen by typing', (await focused()).value === 'DEVELOPER', (await focused()).value);
  await tabTo('Add member');
  await key('Enter');
  await page.locator('.notice code').waitFor();
  await focusKept('Workspace: the focus stays after adding a member');
  await walk('Members');
  await tabTo('Remove access');
  await key('Enter');
  let inside = true;
  for (let i = 0; i < 6; i++) {
    const x = await focused();
    inside &&= x.inDialog || x.tag === 'BODY';
    await key('Tab');
  }
  check('Workspace: Tab stays inside an open dialog', inside);
  await key('Escape');
  check('Workspace: Escape cancels and returns the focus', (await page.locator('dialog[open]').count()) === 0 && (await focused()).name === 'Remove access', (await focused()).name);

  await page.goto('/projects');
  await h1('Projects');
  await walk('Projects');
  await tabTo('New project');
  await key('Enter');
  await h1('New project');
  check('Project: opening a page moves the focus to it', await page.evaluate(() => document.activeElement.id === 'main'));
  await walk('Project form');
  await fill('Project name', 'Keyboard shop');
  await fill('Allowed routes', '/products');
  await fill('Base URL', 'http://localhost:3000');
  await key('Enter');
  await page.locator('.error').waitFor();
  f = await focused();
  check('Project: a refused address takes the focus', f.name === 'Base URL' && f.invalid, JSON.stringify(f));
  await fill('Base URL', 'http://buggyshop:3001');
  await key('Enter');
  await h1('Keyboard shop');
  await focusKept('Project: the focus moves to the saved project');
  await walk('Project detail');
  await tabTo('Archive');
  await key('Enter');
  await tabTo('Cancel');
  await key('Enter');
  check('Project: Cancel returns the focus', (await focused()).name === 'Archive', (await focused()).name);

  await page.goto('/requirements/new');
  await h1('New requirement');
  await page.getByRole('option', { name: 'Keyboard shop' }).waitFor({ state: 'attached' });
  await walk('Requirement form');
  await tabTo('Project');
  await type('Key');
  await fill('Title', 'Keyboard requirement');
  await fill('User story or description', 'As a keyboard user, I want to write requirements without a mouse.');
  await tabTo('Save draft');
  await key('Enter');
  await page.locator('.error').waitFor();
  f = await focused();
  check('Requirement: the missing criterion takes the focus', f.name === 'New criterion 1' && f.invalid, JSON.stringify(f));
  await type('The requirement is saved.');
  await tabTo('Add criterion');
  await key('Space');
  check('Requirement: a new criterion takes the focus', (await focused()).name === 'New criterion 2', (await focused()).name);
  await tabTo('Remove new criterion 2');
  await key('Enter');
  check('Requirement: the focus is kept after removing one', (await focused()).name === 'Add criterion', (await focused()).name);
  await tabTo('Save draft');
  await key('Enter');
  await h1('Keyboard requirement');
  await walk('Requirement detail');
  await tabTo('Mark ready');
  await key('Enter');
  await page.getByRole('link', { name: 'Generate tests' }).waitFor();
  await focusKept('Requirement: the focus stays after marking ready');
  await page.reload();
  await page.getByRole('heading', { name: 'Revisions' }).waitFor();
  await page.locator('summary').first().waitFor();
  for (let i = 0; i < 60 && (await focused()).tag !== 'SUMMARY'; i++) await key('Tab');
  await key('Enter');
  check('Requirement: a revision opens', (await page.locator('details[open]').count()) === 1);
  await page.goto('/requirements');
  await page.getByRole('link', { name: 'Keyboard requirement' }).waitFor();
  await walk('Requirements');

  await page.setViewportSize({ width: 375, height: 812 });
  await page.reload();
  await h1('Requirements');
  await walk('Phone, menu closed');
  const menu = async () => page.evaluate(() => document.querySelector('.menu').getAttribute('aria-expanded'));
  await tabTo('☰ Menu');
  await key('Enter');
  check('Phone: Enter opens the menu', (await menu()) === 'true');
  await key('Escape');
  check('Phone: Escape closes it and returns the focus', (await menu()) === 'false' && (await page.evaluate(() => document.activeElement.className)) === 'menu');
  await page.setViewportSize({ width: 1280, height: 850 });
  await tabTo('Sign out');
  await key('Enter');
  await h1('Sign in to ReleaseGuard');
  await focusKept('Sign-out: the focus moves into the sign-in page');
} catch (e) {
  failures++;
  console.log(`FAIL  stopped early: ${e.message.split('\n').slice(0, 4).join(' ')}; focus: ${JSON.stringify(await focused())}`);
  await page.screenshot({ path: '/out/keyboard-stopped.png', fullPage: true });
}
await browser.close();
console.log(`\n${checks} checks, ${failures} failed`);
process.exit(failures ? 1 : 0);
