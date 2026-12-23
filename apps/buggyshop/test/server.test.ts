import assert from 'node:assert/strict';
import { once } from 'node:events';
import { readFile } from 'node:fs/promises';
import type { AddressInfo } from 'node:net';
import { after, test } from 'node:test';
import { parseDefects, registry, slowSequence } from '../server/defects.ts';
import { createShop } from '../server/shop.ts';
import { catalogue } from '../server/catalogue.ts';
import { money } from '../src/api.ts';

const account = { email: 'qa@buggyshop.example', password: 'only-for-this-test' };
const shops: ReturnType<typeof createShop>[] = [];
after(() => shops.forEach((shop) => (shop.close(), shop.closeAllConnections())));

async function open(...defects: string[]) {
  const shop = createShop({ defects: new Set(defects), delayMs: 300, seed: 8, account });
  shops.push(shop);
  shop.listen(0, '127.0.0.1');
  await once(shop, 'listening');
  const base = `http://127.0.0.1:${(shop.address() as AddressInfo).port}`;
  const post = (path: string, body: unknown, cookie = '') =>
    fetch(base + path, { method: 'POST', headers: { 'Content-Type': 'application/json', cookie }, body: JSON.stringify(body) });
  return { base, post };
}
const cart = (quantity: number, coupon: string | null = null) => ({ items: [{ id: 'trail-backpack', quantity }], coupon });

test('defect list: accepts known IDs, refuses unknown ones', () => {
  assert.deepEqual([...parseDefects(' BUG-03, BUG-07 ')], ['BUG-03', 'BUG-07']);
  assert.equal(parseDefects('none').size, 0);
  assert.equal(parseDefects('').size, 0);
  assert.throws(() => parseDefects('BUG-99'), /BUG-99/);
});

test('registry lists the eight defects, all off by default', () => {
  assert.deepEqual(registry.map((defect) => defect.id), Array.from({ length: 8 }, (_, index) => `BUG-0${index + 1}`));
  assert.ok(registry.every((defect) => !defect.enabledByDefault));
});

test('the slow pattern depends only on its seed', () => {
  const take = (seed: number) => {
    const sequence = slowSequence(seed);
    return Array.from({ length: 30 }, () => sequence.next().value);
  };
  assert.deepEqual(take(8), take(8));
  assert.notDeepEqual(take(8), take(9));
});

test('health reports version, defects and build label', async () => {
  const healthy = await (await fetch(`${(await open()).base}/health`)).json();
  assert.deepEqual(healthy, { status: 'UP', version: '1.0.0', defects: [], build: '1.0.0+none' });
  const buggy = await (await fetch(`${(await open('BUG-04', 'BUG-01')).base}/health`)).json();
  assert.equal(buggy.build, '1.0.0+BUG-01.BUG-04');
});

test('prices: quantity and one 10 percent discount', async () => {
  const { post } = await open();
  const quote = await (await post('/api/quote', cart(3, 'save10'))).json();
  assert.deepEqual([quote.subtotalCents, quote.discountCents, quote.totalCents], [750000, 75000, 675000]);
});

test('shows rupees as in India, with paise only when there are some', () => {
  assert.deepEqual([250000, 31410, 12500000, 0].map(money), ['₹2,500', '₹314.10', '₹1,25,000', '₹0']);
});

test('every product has a price in whole rupees and a picture', async () => {
  const pictures = await readFile(new URL('../src/ProductPicture.tsx', import.meta.url), 'utf8');
  for (const { id, priceCents } of catalogue) {
    assert.ok(priceCents > 0 && priceCents % 100 === 0, id);
    assert.match(pictures, new RegExp(`^  '?${id}'?: \\{$`, 'm'), id);
  }
});

test('orders need a session, and the session cookie is protected', async () => {
  const { post } = await open();
  const order = { ...cart(1), name: 'Test Shopper', address: '1 Example Street' };
  assert.equal((await post('/api/orders', order)).status, 401);
  const signedIn = await post('/api/session', account);
  const cookie = signedIn.headers.get('set-cookie') ?? '';
  assert.match(cookie, /HttpOnly; SameSite=Strict/);
  const placed = await post('/api/orders', order, cookie.split(';')[0]);
  assert.equal((await placed.json()).orderNumber, 'BS-1001');
});

test('refuses bad input without failing', async () => {
  const { base, post } = await open();
  assert.equal((await post('/api/quote', { items: 'x' })).status, 400);
  assert.equal((await post('/api/quote', cart(0))).status, 422);
  assert.equal((await post('/api/quote', cart(1.5))).status, 422);
  assert.equal((await post('/api/quote', { items: [{ id: 'nope', quantity: 1 }] })).status, 422);
  assert.equal((await post('/api/quote', [])).status, 400);
  assert.equal((await post('/api/session', { email: 5 })).status, 400);
  assert.equal((await post('/api/quote', { coupon: 'x'.repeat(20_000) })).status, 413);
  assert.equal((await fetch(`${base}/api/quote`, { method: 'POST', body: '{}' })).status, 415);
  assert.equal((await fetch(`${base}/api/unknown`)).status, 404);
  assert.equal((await fetch(`${base}/%E0%A4%A`)).status, 400);
});

test('serves only built files, with a strict content policy', async () => {
  const { base } = await open();
  const page = await fetch(`${base}/products`);
  assert.match(page.headers.get('content-security-policy') ?? '', /default-src 'self'/);
  assert.equal((await fetch(`${base}/icon.svg`)).headers.get('content-type'), 'image/svg+xml');
  for (const path of ['/..%2fpackage.json', '/..%2fserver%2fshop.ts', '/assets/..%2f..%2fserver%2fmain.js']) {
    const response = await fetch(base + path);
    assert.doesNotMatch(await response.text(), /createShop|buggyshop"/, path);
  }
});
