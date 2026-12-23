import { randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { readdirSync, readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import type { AddressInfo } from 'node:net';
import { chromium, type Browser } from 'playwright';
import { registry, slowSequence } from '../server/defects.ts';
import { createShop } from '../server/shop.ts';
import { runPlan, type Outcome, type Plan } from './run-plan.ts';

const folder = new URL('../known-tests/', import.meta.url);
const plans = new Map<string, Plan>(
  readdirSync(folder).sort().map((file) => [file.replace('.json', ''), JSON.parse(readFileSync(new URL(file, folder), 'utf8'))]),
);
const SEED = 8;
const REPEATS = 10;
const steady = [...plans.keys()].filter((name) => !registry.some((defect) => defect.id === name && defect.intermittent));
let checks = 0;
let failures = 0;

function report(ok: boolean, text: string) {
  checks += 1;
  if (!ok) failures += 1;
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${text}`);
}

function judge(setup: string, active: Set<string>, name: string, outcome: Outcome) {
  const defect = registry.find((candidate) => candidate.id === name);
  const shouldFail = defect !== undefined && active.has(name);
  const seen = outcome.passed ? 'passed' : `failed at ${outcome.stepKey}: ${outcome.reason}`;
  const ok = shouldFail ? !outcome.passed && outcome.stepKey === defect.failsAt : outcome.passed;
  report(ok, `[${setup}] ${name} ${seen}${shouldFail ? ' (defect detected)' : ''}`);
}

async function inBatches<T>(items: T[], size: number, work: (item: T) => Promise<void>) {
  for (let start = 0; start < items.length; start += size) await Promise.all(items.slice(start, start + size).map(work));
}

async function withShop(defects: string[], use: (url: string, data: Record<string, string>) => Promise<void>) {
  const data = { QA_EMAIL: 'qa.shopper@buggyshop.example', QA_PASSWORD: randomBytes(16).toString('hex') };
  const shop = createShop({
    defects: new Set(defects),
    delayMs: 20_000,
    seed: SEED,
    account: { email: data.QA_EMAIL, password: data.QA_PASSWORD },
  });
  shop.listen(0, '127.0.0.1');
  await once(shop, 'listening');
  try {
    await use(`http://127.0.0.1:${(shop.address() as AddressInfo).port}`, data);
  } finally {
    shop.close();
    shop.closeAllConnections();
  }
}

async function matrix(browser: Browser) {
  const setups = ['none', ...registry.map((defect) => defect.id)];
  await inBatches(setups, 3, (setup) =>
    withShop(setup === 'none' ? [] : [setup], async (url, data) => {
      const active = new Set(setup === 'none' ? [] : [setup]);
      const names = steady.filter((name) => setup === 'none' || !name.startsWith('healthy-'));
      const outcomes = await Promise.all(names.map((name) => runPlan(browser, url, plans.get(name)!, data)));
      names.forEach((name, index) => judge(setup, active, name, outcomes[index]!));
      if (!active.has('BUG-08')) judge(setup, active, 'BUG-08', await runPlan(browser, url, plans.get('BUG-08')!, data));
    }),
  );
}

async function intermittent(browser: Browser) {
  const sequence = slowSequence(SEED);
  const expected = Array.from({ length: REPEATS }, () => (sequence.next().value ? 'F' : 'P')).join('');
  const patterns: Record<string, string> = {};
  const repeat = (label: string, defects: string[]) =>
    withShop(defects, async (url, data) => {
      patterns[label] = '';
      for (let attempt = 0; attempt < REPEATS; attempt += 1) {
        const outcome = await runPlan(browser, url, plans.get('BUG-08')!, data);
        patterns[label] += outcome.passed ? 'P' : outcome.stepKey === 'A1' ? 'F' : '?';
      }
    });
  await Promise.all([repeat('first', ['BUG-08']), repeat('after reset', ['BUG-08']), repeat('healthy', [])]);
  report(expected.includes('F') && expected.includes('P'), `[BUG-08] expected pattern ${expected} has both outcomes`);
  report(patterns.first === expected, `[BUG-08] ${REPEATS} attempts gave ${patterns.first}`);
  report(patterns['after reset'] === expected, `[BUG-08] the same after a reset: ${patterns['after reset']}`);
  report(patterns.healthy === 'P'.repeat(REPEATS), `[none] BUG-08 test gave ${patterns.healthy}`);
}

async function accessibility(browser: Browser) {
  const axe = createRequire(import.meta.url).resolve('axe-core/axe.min.js');
  await withShop([], async (url) => {
    for (const path of ['/login', '/register', '/products', '/products/trail-backpack', '/cart', '/checkout']) {
      const context = await browser.newContext({ bypassCSP: true });
      const page = await context.newPage();
      const errors: string[] = [];
      page.on('pageerror', (error) => errors.push(error.message));
      await context.addInitScript(() => {
        localStorage.setItem('buggyshop-cart', '{"items":[{"id":"trail-backpack","quantity":1}],"coupon":"SAVE10"}');
      });
      await page.goto(url + path, { waitUntil: 'networkidle' });
      await page.addScriptTag({ path: axe });
      const found = await page.evaluate(async () => {
        const result = await (window as unknown as { axe: { run(): Promise<{ violations: { id: string }[] }> } }).axe.run();
        return result.violations.map((violation) => violation.id);
      });
      report(found.length === 0 && errors.length === 0, `[accessibility] ${path} ${[...found, ...errors].join(', ') || 'no violations'}`);
      await context.close();
    }
  });
}

async function running(browser: Browser, url: string) {
  const health = (await (await fetch(`${url}/health`)).json()) as { defects: string[]; build: string };
  const active = new Set(health.defects);
  const data = { QA_EMAIL: process.env.RG_QA_EMAIL ?? '', QA_PASSWORD: process.env.RG_QA_PASSWORD ?? '' };
  console.log(`Shop build ${health.build}`);
  const names = [...steady, 'BUG-08'].filter((name) => active.size === 0 || !name.startsWith('healthy-'));
  if (active.has('BUG-08')) names.pop();
  await Promise.all(names.map(async (name) => judge(health.build, active, name, await runPlan(browser, url, plans.get(name)!, data))));
}

const browser = await chromium.launch();
try {
  const url = process.argv[2];
  if (url) await running(browser, url);
  else await Promise.all([matrix(browser), intermittent(browser)]).then(() => accessibility(browser));
} finally {
  await browser.close();
}
console.log(`\n${checks} checks, ${failures} failed`);
process.exitCode = failures === 0 ? 0 : 1;
