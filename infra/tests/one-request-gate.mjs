import { closeSync, openSync, readFileSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';

const upstream = process.env.UPSTREAM;
const forbidden = JSON.parse(readFileSync('/run/forbidden.json', 'utf8'));
const keep = (name, value) => writeFileSync(`/out/${name}`, `${JSON.stringify(value, null, 2)}\n`);
let seen = 0;
const started = Date.now();
createServer(async (request, response) => {
  const parts = [];
  for await (const part of request) parts.push(part);
  const bytes = Buffer.concat(parts);
  const text = bytes.toString();
  const refuse = (why) => {
    keep('gate-refused.json', { why, seen });
    console.log(`REFUSED ${why}`);
    response.writeHead(400, { 'content-type': 'application/json' }).end('{"error":{"message":"Stopped by the one-request gate","type":"invalid_request_error"}}');
  };
  seen++;
  keep('gate-count.json', { requestsFromCore: seen });
  let body;
  try { body = JSON.parse(text); } catch { return refuse('not JSON'); }
  if (request.method !== 'POST' || request.url !== '/v1/responses') return refuse('other address');
  if (body.model !== 'gpt-6-luna') return refuse('other model');
  if (!(body.max_output_tokens <= 6000) || body.tools?.length || body.stream) return refuse('output limit, tools or stream');
  if (bytes.length > 24_000) return refuse('too large');
  const asked = JSON.parse([body.input.find((i) => i.role === 'user').content].flat().map((c) => c.text ?? c).join(''));
  if (asked.maximumTests !== 2 || asked.elements.length > 20) return refuse('too many tests or elements');
  const found = forbidden.filter((f) => text.toLowerCase().includes(JSON.stringify(f).slice(1, -1).toLowerCase()));
  if (found.length) return refuse(`${found.length} forbidden texts`);
  const key = request.headers.authorization ?? '';
  if (!/^Bearer \S+$/.test(key)) return refuse('no key');
  try { closeSync(openSync('/out/USED', 'wx')); } catch { return refuse('the one request was already used'); }
  keep('request.json', body);
  const start = Date.now();
  try {
    const answer = await fetch(`${upstream}/v1/responses`, { method: 'POST', body: bytes, redirect: 'error', signal: AbortSignal.timeout(115_000),
      headers: { authorization: key, 'content-type': 'application/json', accept: 'application/json' } });
    const back = await answer.text();
    let content;
    try { content = JSON.parse(back); } catch { content = back.slice(0, 4000); }
    content = JSON.parse(JSON.stringify(content).replaceAll(/sk-[A-Za-z0-9_*.-]+/g, '[KEY]').replaceAll(key.slice(7), '[KEY]'));
    keep('response.json', { status: answer.status, requestId: answer.headers.get('x-request-id'), milliseconds: Date.now() - start, body: content });
    const headers = { 'content-type': answer.headers.get('content-type') ?? 'application/json' };
    for (const h of ['x-request-id', 'retry-after']) if (answer.headers.get(h)) headers[h] = answer.headers.get(h);
    response.writeHead(answer.status, headers).end(back);
  } catch (e) {
    keep('response.json', { status: null, failure: `${e.name} ${e.cause?.code ?? ''}`.trim(), milliseconds: Date.now() - start });
    response.destroy();
  }
}).listen(9100, '127.0.0.1', () => console.log(`Gate ready after ${Date.now() - started} ms`));
