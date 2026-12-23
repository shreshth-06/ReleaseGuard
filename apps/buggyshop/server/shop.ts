import { randomBytes, scryptSync, timingSafeEqual } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http';
import { extname, join, normalize, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { catalogue } from './catalogue.ts';
import { slowSequence } from './defects.ts';

export const VERSION = '1.0.0';
const PAGE_SIZE = 6;
const MAX_BODY = 10_000;
const MAX_RECORDS = 1_000;
const DIST = fileURLToPath(new URL('../dist/', import.meta.url));
const TYPES: Record<string, string> = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.svg': 'image/svg+xml',
};

export interface ShopOptions {
  defects: Set<string>;
  delayMs: number;
  seed: number;
  account: { email: string; password: string };
}

class Rejected extends Error {
  readonly status: number;
  readonly field: string | undefined;
  constructor(status: number, message: string, field?: string) {
    super(message);
    this.status = status;
    this.field = field;
  }
}

interface CartInput {
  items: { id: string; quantity: number }[];
  coupon: string | null;
}

export function createShop({ defects, delayMs, seed, account }: ShopOptions): Server {
  const on = (id: string) => defects.has(id);
  const accounts = new Map<string, { salt: Buffer; hash: Buffer }>();
  const sessions = new Map<string, string>();
  const slow = slowSequence(seed);
  let orders = 0;

  const addAccount = (email: string, password: string) => {
    const salt = randomBytes(16);
    accounts.set(email.toLowerCase(), { salt, hash: scryptSync(password, salt, 32) });
  };
  addAccount(account.email, account.password);

  const validEmail = (email: string) => /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email);

  function credentials(body: Record<string, unknown>) {
    const email = text(body.email, 254).trim();
    const password = text(body.password, 200);
    if (email === '') throw new Rejected(422, 'Enter your email address.', 'email');
    if (!validEmail(email) && !on('BUG-01')) throw new Rejected(422, 'Enter a valid email address.', 'email');
    if (password === '') throw new Rejected(422, 'Enter your password.', 'password');
    return { email, password };
  }

  function startSession(response: ServerResponse, email: string) {
    if (sessions.size >= MAX_RECORDS) sessions.clear();
    const id = randomBytes(24).toString('base64url');
    sessions.set(id, email);
    response.setHeader('Set-Cookie', `sid=${id}; HttpOnly; SameSite=Strict; Path=/`);
    return { email };
  }

  const sessionId = (request: IncomingMessage) => /(?:^|;\s*)sid=([\w-]+)/.exec(request.headers.cookie ?? '')?.[1] ?? '';

  function quote({ items, coupon }: CartInput) {
    const lines = items.map(({ id, quantity }) => {
      const product = catalogue.find((candidate) => candidate.id === id);
      if (!product) throw new Rejected(422, 'A product in your cart is no longer sold.');
      return { id, name: product.name, quantity, unitCents: product.priceCents, lineCents: product.priceCents * quantity };
    });
    if (coupon !== null && coupon !== 'SAVE10') throw new Rejected(422, 'This coupon is not valid.', 'coupon');
    const subtotalCents = lines.reduce((sum, line) => sum + (on('BUG-03') ? line.unitCents : line.lineCents), 0);
    let totalCents = subtotalCents;
    if (coupon) totalCents -= Math.round(totalCents / 10);
    if (coupon && on('BUG-04')) totalCents -= Math.round(totalCents / 10);
    return { lines, coupon, subtotalCents, discountCents: subtotalCents - totalCents, totalCents };
  }

  function search(url: URL) {
    const query = (url.searchParams.get('q') ?? '').trim().toLowerCase().slice(0, 100);
    const matches = catalogue.filter((product) => product.name.toLowerCase().includes(query));
    const pages = Math.max(1, Math.ceil(matches.length / PAGE_SIZE));
    const page = Math.min(pages, Math.max(1, Number.parseInt(url.searchParams.get('page') ?? '1', 10) || 1));
    const start = (page - 1) * PAGE_SIZE + (on('BUG-05') && query !== '' && page > 1 ? 1 : 0);
    return { products: matches.slice(start, page * PAGE_SIZE), total: matches.length, page, pages };
  }

  async function api(request: IncomingMessage, response: ServerResponse, url: URL): Promise<unknown> {
    const route = `${request.method} ${url.pathname}`;
    const product = /^GET \/api\/products\/([a-z-]+)(\/stock)?$/.exec(route);
    if (product) {
      const found = catalogue.find((candidate) => candidate.id === product[1]);
      if (!found) throw new Rejected(404, 'Product not found.');
      if (!product[2]) return found;
      if (on('BUG-08') && slow.next().value) await new Promise((resolve) => setTimeout(resolve, delayMs).unref());
      return { available: true };
    }
    switch (route) {
      case 'GET /api/start':
        return { email: sessions.get(sessionId(request)) ?? null, keepCart: !on('BUG-07') };
      case 'GET /api/products':
        return search(url);
      case 'POST /api/session': {
        const { email, password } = credentials(await body(request));
        const known = accounts.get(email.toLowerCase());
        if (!known || !timingSafeEqual(scryptSync(password, known.salt, 32), known.hash)) {
          throw new Rejected(401, on('BUG-02') ? '' : 'Incorrect email or password.');
        }
        return startSession(response, email);
      }
      case 'DELETE /api/session':
        sessions.delete(sessionId(request));
        response.setHeader('Set-Cookie', 'sid=; HttpOnly; SameSite=Strict; Path=/; Max-Age=0');
        return {};
      case 'POST /api/accounts': {
        const { email, password } = credentials(await body(request));
        if (password.length < 8) throw new Rejected(422, 'Use at least 8 characters.', 'password');
        if (accounts.has(email.toLowerCase())) throw new Rejected(409, 'An account with this email already exists.', 'email');
        if (accounts.size >= MAX_RECORDS) throw new Rejected(503, 'The shop is full. Restart it to reset its data.');
        addAccount(email, password);
        return startSession(response, email);
      }
      case 'POST /api/quote':
        return quote(cart(await body(request)));
      case 'POST /api/orders': {
        if (!sessions.has(sessionId(request))) throw new Rejected(401, 'Sign in to place an order.');
        const input = await body(request);
        const order = cart(input);
        if (order.items.length === 0 && !on('BUG-06')) throw new Rejected(422, 'Your cart is empty.');
        if (text(input.name, 200).trim() === '') throw new Rejected(422, 'Enter your full name.', 'name');
        if (text(input.address, 500).trim() === '') throw new Rejected(422, 'Enter your delivery address.', 'address');
        orders += 1;
        return { orderNumber: `BS-${1000 + orders}`, totalCents: quote(order).totalCents, giftWrap: input.giftWrap === true };
      }
      default:
        throw new Rejected(404, 'Not found.');
    }
  }

  return createServer(async (request, response) => {
    response.setHeader('Content-Security-Policy', "default-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'");
    response.setHeader('X-Content-Type-Options', 'nosniff');
    response.setHeader('Cache-Control', 'no-store');
    try {
      const url = new URL(request.url ?? '/', 'http://shop');
      if (url.pathname === '/health') {
        const active = [...defects].sort();
        return json(response, 200, { status: 'UP', version: VERSION, defects: active, build: `${VERSION}+${active.join('.') || 'none'}` });
      }
      if (url.pathname.startsWith('/api/')) return json(response, 200, await api(request, response, url));
      if (request.method !== 'GET' && request.method !== 'HEAD') throw new Rejected(405, 'Not allowed.');
      await page(response, url.pathname);
    } catch (error) {
      if (error instanceof Rejected) return json(response, error.status, { message: error.message, field: error.field });
      if (error instanceof URIError || (error as NodeJS.ErrnoException).code === 'ERR_INVALID_URL') return json(response, 400, { message: 'Bad request.' });
      console.error('Unhandled error', error);
      json(response, 500, { message: 'Something went wrong.' });
    }
  });
}

function text(value: unknown, max: number): string {
  if (value === undefined || value === null) return '';
  if (typeof value !== 'string' || value.length > max) throw new Rejected(400, 'Bad request.');
  return value;
}

function cart(input: Record<string, unknown>): CartInput {
  const items = input.items;
  if (!Array.isArray(items) || items.length > catalogue.length) throw new Rejected(400, 'Bad request.');
  for (const item of items) {
    const ok = typeof item?.id === 'string' && Number.isInteger(item.quantity) && item.quantity >= 1 && item.quantity <= 10;
    if (!ok) throw new Rejected(422, 'Choose a quantity from 1 to 10.');
  }
  const coupon = text(input.coupon, 40).trim().toUpperCase();
  return { items, coupon: coupon === '' ? null : coupon };
}

async function body(request: IncomingMessage): Promise<Record<string, unknown>> {
  if (!request.headers['content-type']?.startsWith('application/json')) throw new Rejected(415, 'Send JSON.');
  const chunks: Buffer[] = [];
  let size = 0;
  for await (const chunk of request) {
    size += chunk.length;
    if (size > MAX_BODY) throw new Rejected(413, 'Too large.');
    chunks.push(chunk);
  }
  try {
    const parsed: unknown = JSON.parse(Buffer.concat(chunks).toString('utf8'));
    if (typeof parsed === 'object' && parsed !== null && !Array.isArray(parsed)) return parsed as Record<string, unknown>;
  } catch {
    // Shreshth :: Reported below, the same as any other unusable body.
  }
  throw new Rejected(400, 'Bad request.');
}

function json(response: ServerResponse, status: number, value: unknown) {
  if (response.destroyed) return;
  response.writeHead(status, { 'Content-Type': 'application/json' }).end(JSON.stringify(value));
}

async function page(response: ServerResponse, pathname: string) {
  const file = normalize(join(DIST, decodeURIComponent(pathname)));
  const type = TYPES[extname(file)];
  if (file.startsWith(DIST + (DIST.endsWith(sep) ? '' : sep)) && type && !file.includes('\0')) {
    const content = await readFile(file).catch(() => null);
    if (content) return void response.writeHead(200, { 'Content-Type': type }).end(content);
    throw new Rejected(404, 'Not found.');
  }
  response.writeHead(200, { 'Content-Type': TYPES['.html'] }).end(await readFile(join(DIST, 'index.html')));
}
