import http from 'node:http';

const SHOP = { host: process.env.SHOP_HOST, port: 3001 };
const page = (status, title, text) => (_, res) => res.writeHead(status, { 'Content-Type': 'text/html' }).end(`<!doctype html><title>${title}</title><h1>${title}</h1><p>${text}</p>`);
const answer = (status, message) => (_, res) => res.writeHead(status, { 'Content-Type': 'application/json' }).end(JSON.stringify({ message }));
const redirect = (to) => (_, res) => res.writeHead(302, { Location: to }).end();
const reset = (req) => req.socket.resetAndDestroy();
const close = (req) => req.socket.destroy();
const hang = () => {};
const drip = (_, res) => { res.writeHead(200, { 'Content-Type': 'text/html' }); const t = setInterval(() => res.write(' '), 500); res.on('close', () => clearInterval(t)); };
const change = (edit) => (req, res) => forward(req, res, edit);
const json = (edit) => change((body) => JSON.stringify(edit(JSON.parse(body))));
const truncate = (req, res) => forward(req, res, (body) => body, true);

function forward(req, res, edit, cut = false) {
  const up = http.request({ ...SHOP, method: req.method, path: req.url, headers: { ...req.headers, host: `${SHOP.host}:${SHOP.port}` } }, (r) => {
    const chunks = [];
    r.on('data', (c) => chunks.push(c)).on('end', () => {
      let body = Buffer.concat(chunks);
      if (edit && r.statusCode < 300) body = Buffer.from(edit(body.toString('utf8'), r));
      const headers = { ...r.headers, 'content-length': body.length };
      delete headers['transfer-encoding'];
      res.writeHead(r.statusCode, headers);
      if (cut) res.write(body.subarray(0, body.length >> 1), () => setTimeout(() => req.socket.destroy(), 50));
      else res.end(body);
    });
  });
  up.on('error', () => req.socket.destroy());
  req.pipe(up);
}

const doc = (r) => r.method === 'GET' && !r.path.startsWith('/api/') && !r.path.startsWith('/assets/');
const script = (r) => r.path.endsWith('.js');
const style = (r) => r.path.endsWith('.css');
const api = (r) => r.path.startsWith('/api/');
const on = (method, path) => (r) => r.method === method && (path instanceof RegExp ? path.test(r.path) : r.path === path);
const quote = on('POST', '/api/quote'), login = on('POST', '/api/session'), orders = on('POST', '/api/orders'), list = on('GET', '/api/products');
const start = on('GET', '/api/start'), item = on('GET', /^\/api\/products\/[a-z-]+$/), stock = on('GET', /\/stock$/), all = () => true;

const broken = answer(500, 'Something went wrong.');
const FAULTS = {
  none: [() => false, hang],
  'products-500': [list, broken],
  'quote-500': [quote, broken],
  'login-500': [login, broken],
  'orders-500': [orders, broken],
  'stock-500': [stock, broken],
  'cart-page-500': [(r) => doc(r) && /^\/(cart|checkout)/.test(r.path), page(500, 'Internal Server Error', 'TypeError')],
  'total-off': [quote, json((q) => ({ ...q, totalCents: q.totalCents + 1 }))],
  'total-zero': [quote, json((q) => ({ ...q, totalCents: 0, subtotalCents: 0 }))],
  'search-ignored': [list, (req, res) => { req.url = '/api/products'; forward(req, res); }],
  'same-page': [list, (req, res) => { req.url = req.url.replace(/page=\d+/, 'page=1'); forward(req, res); }],
  'session-lost': [login, (req, res) => forward(req, res, (b, r) => { delete r.headers['set-cookie']; return b; })],
  'script-crash': [script, change((b) => `throw new TypeError("Cannot read properties of undefined (reading 'items')");${b}`)],
  'render-crash': [quote, json((q) => ({ ...q, lines: null }))],
  'coupon-refused': [quote, (req, res) => forward(req, res, (b) => { const q = JSON.parse(b); return JSON.stringify({ ...q, coupon: null, discountCents: 0, totalCents: q.subtotalCents }); })],
  'order-wrong': [orders, json((o) => ({ ...o, totalCents: o.totalCents * 2, giftWrap: !o.giftWrap }))],
  'items-twice': [list, json((p) => ({ ...p, products: p.products.flatMap((x) => [x, { ...x, id: `${x.id}-copy` }]) }))],
  'quote-slow': [quote, (req, res) => setTimeout(() => forward(req, res), 20_000)],
  'wrong-landing': [(r) => doc(r) && r.path === '/cart', redirect('/login')],
  'gateway-502': [doc, page(502, '502 Bad Gateway', 'nginx')],
  'gateway-503': [doc, page(503, '503 Service Unavailable', 'No server is available to handle this request.')],
  'api-502': [api, page(502, '502 Bad Gateway', 'nginx')],
  'api-503': [api, page(503, '503 Service Temporarily Unavailable', 'nginx')],
  'api-504': [api, page(504, '504 Gateway Time-out', 'nginx')],
  'login-503': [login, page(503, 'Service Unavailable', 'upstream connect error')],
  'other-app': [doc, page(200, 'Welcome to nginx!', 'If you see this page, the web server is successfully installed.')],
  'maintenance': [doc, page(200, 'Scheduled maintenance', 'This environment is being updated. Please come back later.')],
  'assets-missing': [(r) => r.path.startsWith('/assets/'), page(404, '404 Not Found', 'nginx')],
  'no-data': [list, json((p) => ({ ...p, products: [], total: 0, pages: 1 }))],
  'no-account': [login, answer(401, 'Incorrect email or password.')],
  'account-locked': [login, answer(403, 'This account is disabled.')],
  'other-data': [(r) => list(r) || item(r), change((b) => b.replaceAll('Trail Backpack', 'Sample Article 1').replaceAll('Mug', 'Article'))],
  'single-sign-on': [doc, redirect('http://sso.example.test/login?next=shop')],
  'https-only': [doc, (req, res) => res.writeHead(301, { Location: `https://${req.headers.host}${req.url}` }).end()],
  'doc-401': [doc, page(401, '401 Authorization Required', 'nginx')],
  'doc-403': [doc, page(403, '403 Forbidden', 'nginx')],
  'api-429': [api, answer(429, 'Too many requests.')],
  'storage-full': [(r) => r.method === 'POST', answer(507, 'Insufficient storage.')],
  'doc-reset': [doc, reset],
  'doc-empty': [doc, close],
  'doc-hang': [doc, hang],
  'doc-drip': [doc, drip],
  'doc-cut': [doc, truncate],
  'later-doc-reset': [(r) => doc(r) && /^\/(cart|checkout)/.test(r.path), reset],
  'later-doc-hang': [(r) => doc(r) && /^\/(cart|checkout)/.test(r.path), hang],
  'api-reset': [api, reset],
  'api-hang': [api, hang],
  'api-cut': [api, truncate],
  'script-reset': [script, reset],
  'script-cut': [script, truncate],
  'script-hang': [script, hang],
  'list-reset': [list, reset],
  'list-hang': [list, hang],
  'login-reset': [login, reset],
  'login-hang': [login, hang],
  'quote-reset': [quote, reset],
  'quote-empty': [quote, close],
  'posts-reset': [(r) => r.method === 'POST', reset],
  'stock-reset': [stock, reset],
  'all-reset': [all, reset],
  'product-page-500': [item, broken],
  'total-nan': [quote, json((q) => ({ ...q, totalCents: 'none', subtotalCents: 'none' }))],
  'discount-ignored': [quote, json((q) => ({ ...q, totalCents: q.subtotalCents }))],
  'search-empty': [(r) => list(r) && r.query.includes('q=m'), json((p) => ({ ...p, products: [], total: 0, pages: 1 }))],
  'stock-wrong': [stock, json(() => ({ available: false }))],
  'orders-404': [orders, answer(404, 'Not found.')],
  'login-400': [login, answer(400, 'Bad request.')],
  'login-wrong-message': [login, answer(401, 'error.auth.17')],
  'missing-translation': [script, change((b) => b.replaceAll('Apply coupon', 'cart.coupon.apply').replaceAll('Sign in', 'session.start').replaceAll('Next page', 'list.next'))],
  'start-500': [start, broken],
  'styles-hide-buttons': [style, change((b) => `${b} main button{display:none!important}`)],
  'cart-page-404': [(r) => doc(r) && /^\/(cart|checkout)/.test(r.path), page(404, 'Page not found', 'This page does not exist.')],
  'doc-404': [doc, page(404, '404 Not Found', 'nginx')],
  'doc-429': [doc, page(429, '429 Too Many Requests', 'nginx')],
  'doc-504': [doc, page(504, '504 Gateway Time-out', 'nginx')],
  'directory-listing': [doc, page(200, 'Index of /', '../')],
  'api-404': [api, page(404, '404 Not Found', 'nginx')],
  'api-401': [api, page(401, '401 Authorization Required', 'nginx')],
  'api-html': [api, page(200, 'Welcome', 'Default page')],
  'old-build': [script, change((b) => b.replaceAll('Coupon code', 'Voucher').replaceAll(' to cart', ' to basket').replaceAll('Search products', 'Find'))],
  'catalogue-short': [list, json((p) => ({ ...p, products: p.products.slice(0, 1).map((x) => ({ ...x, id: 'sample', name: 'Sample' })), total: 1, pages: 1 }))],
  'other-prices': [quote, json((q) => ({ ...q, subtotalCents: Math.round(q.subtotalCents * 1.19), totalCents: Math.round(q.totalCents * 1.19) }))],
  'orders-readonly': [orders, answer(503, 'This environment is read-only.')],
  'products-doc-reset': [(r) => doc(r) && r.path.startsWith('/products'), reset],
  'style-hang': [style, hang],
  'start-reset': [start, reset],
  'start-hang': [start, hang],
  'orders-reset': [orders, reset],
  'orders-hang': [orders, hang],
  'quote-hang': [quote, hang],
  'stock-hang': [stock, hang],
  'list-cut': [list, truncate],
  'login-cut': [login, truncate],
  'item-reset': [item, reset],
  'item-hang': [item, hang],
};

if (process.argv[2] === 'names') {
  console.log(Object.keys(FAULTS).join('\n'));
} else {
  const server = http.createServer((req, res) => {
    const [matches, effect] = FAULTS[(req.headers.host ?? '').split(':')[0].replace(/^f-/, '')] ?? [];
    const [path, query = ''] = req.url.split('?');
    const r = { method: req.method, path, query };
    if (!effect) return page(500, 'No such fault', '')(req, res);
    if (matches(r)) effect(req, res);
    else forward(req, res);
  });
  server.requestTimeout = 0;
  server.listen(3001);
  process.on('SIGTERM', () => process.exit(0));
}
