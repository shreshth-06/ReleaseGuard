import json, pathlib, sys
from decimal import Decimal
from jsonschema import Draft202012Validator

out = pathlib.Path(sys.argv[1])
load = lambda name: json.loads((out / name).read_text())
results = []
def check(name, ok, detail=''):
    results.append(ok)
    print(f"{'PASS' if ok else 'FAIL'}  {name}{'' if ok else f': {detail}'}")

sent, got, core = load('request.json'), load('response.json'), load('core.json')
body = got.get('body')
check('OpenAI accepted the request', got['status'] == 200 and body.get('status') == 'completed', json.dumps(got)[:1500])
check('Core sent one request and no more', load('gate-count.json')['requestsFromCore'] == 1)
if got['status'] != 200: raise SystemExit(1)
text = ''.join(c.get('text', '') for o in body['output'] if o['type'] == 'message' for c in o['content'])
try: answer = json.loads(text)
except ValueError: answer = None
if answer is None:
    check('The answer is JSON', False, text[:300]); raise SystemExit(1)
for name, schema in (('the schema that was sent', sent['text']['format']['schema']), ('the contract file', json.loads(pathlib.Path('contracts/json-schema/ai-test-answer.v1.schema.json').read_text()))):
    errors = [f"{e.json_path} {e.validator}" for e in Draft202012Validator(schema).iter_errors(answer)]
    check(f'The answer is valid against {name}', not errors, errors)
given = json.loads(''.join(c if isinstance(c, str) else c['text'] for c in [next(i for i in sent['input'] if i['role'] == 'user')['content']] for c in ([c] if isinstance(c, str) else c)))
tests = answer['proposedTests']
steps = [s for t in tests for s in t['steps'] + t['expectedAssertions']]
stored = {e['key']: e for e in core['elements']}
refs = [s['elementRef'] for s in steps if s['elementRef']]
check('1 or 2 tests', 1 <= len(tests) <= 2, len(tests))
check(f'All {len(refs)} element references were sent and are stored, found exactly once', bool(refs) and all(r in {e['key'] for e in given['elements']} and stored.get(r, {}).get('matches') == 1 for r in refs), refs)
check('No step lacks an element', not any(s['unresolved'] for s in steps), [s['unresolved'] for s in steps if s['unresolved']])
ids = {c['id'] for c in given['criteria']}
check('Every test names real criteria', all(t['criterionIds'] and set(t['criterionIds']) <= ids for t in tests))
check('Every expected result names a criterion of its test', all(a['criterionId'] in t['criterionIds'] for t in tests for a in t['expectedAssertions']), [(t['criterionIds'], a['criterionId']) for t in tests for a in t['expectedAssertions']])
check('Every path is an allowed page', all(s['relativePath'] in given['pages'] for s in steps if s['relativePath']), [s['relativePath'] for s in steps])
check('Account data is used by name only', all(s['valueRef'] in given['dataReferences'] for s in steps if s['valueRef']))
check('Core saved every proposal for human review', core['job']['status'] == 'SUCCEEDED' and len(core['tests']) == len(tests) and {t['status'] for t in core['tests']} == {'NEEDS_REVIEW'}, json.dumps(core)[-900:])
check('Nothing was approved by itself', all(t['reviewed_by'] is None for t in core['tests']))
call = core['calls'][0] if len(core['calls']) == 1 else {}
usage = body['usage']
check('Core recorded one call with the tokens OpenAI reported', (call.get('input_tokens'), call.get('output_tokens')) == (usage['input_tokens'], usage['output_tokens']), core['calls'])
cost = (Decimal(usage['input_tokens']) * Decimal('0.10') + Decimal(usage['output_tokens']) * Decimal('0.50')) / 1_000_000
check('Core recorded the estimated cost', call.get('estimated_cost_usd') is not None and abs(Decimal(str(call['estimated_cost_usd'])) - cost) < Decimal('0.000001'), call)
print(f"\nModel {body['model']}, request {got['requestId']}, {got['milliseconds'] / 1000:.1f} s, {usage['input_tokens']} input tokens (cached {usage['input_tokens_details'].get('cached_tokens')}), {usage['output_tokens']} output tokens, estimated ${cost:.6f}")
print(f"{len(results)} checks, {results.count(False)} failed")
raise SystemExit(not all(results))
