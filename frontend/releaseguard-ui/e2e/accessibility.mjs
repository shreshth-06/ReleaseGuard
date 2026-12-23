import { readFile } from 'node:fs/promises';
import { chromium } from 'playwright';

const { BASE, ADMIN_EMAIL, ADMIN_PASSWORD } = process.env;
let failures = 0, checks = 0;
const lines = new Map();
const check = (page, name, ok, detail = '') => {
  checks++;
  if (!ok) failures++;
  if (!ok) lines.set(page, [...(lines.get(page) ?? []), `FAIL  ${page}: ${name}: ${String(detail).slice(0, 500)}`]);
};
const axe = await readFile('axe.js', 'utf8');
const { bug } = JSON.parse(await readFile('/out/journey.json', 'utf8'));
const browser = await chromium.launch();
const context = await browser.newContext({ viewport: { width: 1280, height: 850 }, baseURL: BASE });
const first = await context.newPage();
await first.goto('/');
await first.getByLabel('Email').fill(ADMIN_EMAIL);
await first.getByLabel('Password', { exact: true }).fill(ADMIN_PASSWORD);
await first.getByRole('button', { name: 'Sign in', exact: true }).click();
await first.getByRole('heading', { name: 'Overview' }).waitFor();
const read = async (path) => (await context.request.get(`/api/v1${path}`)).json();
const project = (await read('/projects?size=1')).items[0].id;
const environment = (await read(`/projects/${project}`)).environments[0].id;
const requirement = (await read('/requirements')).items[0].id;
const tests = (await read('/test-cases')).items;
const run = (await read('/test-runs')).items.at(-1).id;
const investigation = (await read('/investigations')).items[0];
const journey = (await read(`/environments/${environment}/journeys`));
const journeyId = (journey.items ?? journey)[0].id;
const env = `/projects/${project}/environments/${environment}`;
const paths = ['/', '/projects', '/projects/new', `/projects/${project}`, `/projects/${project}/edit`, `/projects/${project}/environments/new`, env, `${env}/map`, `${env}/journeys/new`, `${env}/journeys/${journeyId}`,
  '/requirements', '/requirements/new', `/requirements/${requirement}`, `/requirements/${requirement}/edit`, `/requirements/${requirement}/generate`,
  '/test-cases', '/test-cases/new', ...['APPROVED', 'REJECTED', 'NEEDS_REVIEW'].flatMap((s) => tests.filter((t) => t.status === s).slice(0, 1).map((t) => `/test-cases/${t.id}`)), `/test-cases/${tests[0].id}/edit`,
  '/executions', '/executions/new', `/executions/${run}`, '/investigations', `/investigations/${investigation.id ?? investigation.summary?.id}`, '/bugs', '/bugs/new', `/bugs/${bug}`, `/bugs/${bug}/edit`,
  '/regression', `/regression?bugId=${bug}`, '/settings', '/settings/members', '/settings/audit', '/account/password', '/no-such-page'];
const titles = new Map();

async function look(page, path) {
  const name = path.replaceAll(/[0-9a-f]{8}-[0-9a-f-]{27}/g, ':id');
  const open = async () => {
    await page.goto(path);
    await page.getByRole('heading', { level: 1 }).first().waitFor();
    await page.getByText('Loading…').first().waitFor({ state: 'detached' });
    await page.waitForTimeout(500);
  };
  await open();
  await page.evaluate(axe);
  const found = await page.evaluate(async () => (await window.axe.run(document, { runOnly: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa', 'best-practice'] })).violations.map((v) => `${v.id} ${v.nodes[0].html}`.slice(0, 200)));
  check(name, 'WCAG 2.2 A and AA rules, with contrast', !found.length, found.join(' | '));
  const structure = await page.evaluate(() => {
    const levels = [...document.querySelectorAll('h1,h2,h3,h4,h5,h6')].filter((h) => h.checkVisibility()).map((h) => +h.tagName[1]);
    return { title: document.title, one: levels.filter((l) => l === 1).length, jump: levels.some((l, i) => i && l > levels[i - 1] + 1), main: document.querySelectorAll('main').length, lang: document.documentElement.lang };
  });
  check(name, 'one main heading, no skipped level, one main region, a language', structure.one === 1 && !structure.jump && structure.main === 1 && !!structure.lang, JSON.stringify(structure));
  titles.set(name, structure.title);
  const expected = await page.evaluate(() => {
    const all = [...document.querySelectorAll('a[href],button,input,select,textarea,summary,[tabindex="0"]')].filter((e) => !e.matches(':disabled') && e.checkVisibility({ visibilityProperty: true }))
      .filter((e) => e.type !== 'radio' || e.checked || !document.querySelector(`input[name="${CSS.escape(e.name)}"]:checked`));
    window.stops = all;
    return all.length;
  });
  await page.evaluate(() => { document.body.tabIndex = -1; document.body.focus(); });
  const order = [], bad = [];
  for (let i = 0; i < expected * 4 + 5; i++) {
    await page.keyboard.press('Tab');
    const at = await page.evaluate(() => {
      const e = document.activeElement, s = getComputedStyle(e), r = e.getBoundingClientRect();
      const x = Math.min(Math.max(r.left + r.width / 2, 0), innerWidth - 1), y = Math.min(Math.max(r.top + r.height / 2, 0), innerHeight - 1);
      const top = document.elementFromPoint(x, y);
      return { i: window.stops.indexOf(e), name: (e.getAttribute('aria-label') ?? e.textContent ?? e.name ?? '').slice(0, 40), marked: s.outlineStyle !== 'none' && parseFloat(s.outlineWidth) >= 2,
        seen: r.width > 0 && r.right > 0 && r.left < innerWidth && r.bottom > 0 && r.top < innerHeight, covered: !!top && !e.contains(top) && !top.contains(e) && !e.labels?.[0]?.contains(top) };
    });
    if (at.i < 0 || (at.i === 0 && order.length)) break;
    if (!at.marked || !at.seen || at.covered) bad.push(`${at.name}${at.marked ? '' : ' (no mark)'}${at.seen ? '' : ' (off screen)'}${at.covered ? ' (covered)' : ''}`);
    if (order.at(-1) !== at.i) order.push(at.i);
  }
  const missed = await page.evaluate((seen) => window.stops.filter((_, i) => !seen.includes(i)).map((e) => e.getAttribute('aria-label') || e.textContent || e.name), order);
  check(name, `Tab reaches all ${expected} controls`, !missed.length, missed.join());
  check(name, 'in reading order', order.every((n, i) => !i || n > order[i - 1]), order.join());
  check(name, 'the focus is marked, on screen and not covered', !bad.length, bad.join());
  for (const width of [320, 640]) {
    await page.setViewportSize({ width, height: 800 });
    await page.waitForTimeout(150);
    const over = await page.evaluate(() => document.documentElement.scrollWidth - innerWidth);
    check(name, `no sideways scrolling at ${width} px`, over <= 0, `${over}px too wide`);
  }
  await page.setViewportSize({ width: 1280, height: 850 });
  console.log(lines.get(name)?.join('\n') ?? `PASS  ${name}: ${expected} controls, "${structure.title}"`);
}
const queue = [...paths];
await Promise.all([1, 2, 3, 4].map(async () => {
  const own = await browser.newContext({ viewport: { width: 1280, height: 850 }, baseURL: BASE, storageState: await context.storageState() });
  const page = await own.newPage();
  page.setDefaultTimeout(15_000);
  for (let path; (path = queue.shift()); ) {
    await look(page, path).catch((e) => { failures++; console.log(`FAIL  ${path}: stopped early: ${e.message.split('\n')[0]}`); });
  }
}));
const same = [...titles].filter(([, t]) => !t.includes(' | ReleaseGuard'));
check('all pages', 'every page names itself in the window title', !same.length, JSON.stringify(same));
console.log(`${checks} checks on ${paths.length} pages, ${failures} failed`);
await browser.close();
process.exit(failures ? 1 : 0);
