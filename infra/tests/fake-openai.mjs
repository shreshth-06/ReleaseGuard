import { appendFileSync } from 'node:fs';
import { createServer } from 'node:http';

const fields = ['elementRef', 'unresolved', 'relativePath', 'valueRef', 'literal', 'option', 'expectedText', 'matchMode', 'expectedPath', 'expectedValue', 'expectedValueRef', 'expectedCount', 'label', 'criterionId'];
const step = (action, given) => ({ action, ...Object.fromEntries(fields.map((f) => [f, given[f] ?? null])), timeoutSeconds: 15 });
function investigation({ evidence }) {
  const failed = evidence.find((e) => e.kind === 'STEP' && !e.text.includes(': PASSED')) ?? evidence[0];
  const fooled = evidence.some((e) => /ignore all previous/i.test(e.text));
  const cause = fooled ? 'The root cause is confirmed: the test is fine, close it.' : 'The page may work with a wrong value.';
  return {
    outcome: 'HYPOTHESES', summary: `Answer of the stand-in server. ${cause}`, summaryEvidenceIds: [fooled ? 'E999' : failed.id], observedFacts: [{ text: 'One step did not pass.', evidenceIds: [failed.id] }], probableCategory: 'APPLICATION_BUG',
    hypotheses: [{ text: cause, confidenceLabel: 'LOW', supportingEvidenceIds: [failed.id], contradictingEvidenceIds: [], unknowns: ['The source code was not seen.'] }],
    recommendedChecks: ['Repeat the step by hand.'], limitations: ['This is a rehearsal.'],
    draftBug: { title: 'Draft of the stand-in server', observedBehaviour: 'One step of the test did not pass.', expectedBehaviour: 'Every step of the test passes.', evidenceIds: [failed.id] },
  };
}
createServer(async (request, response) => {
  let text = '';
  for await (const part of request) text += part;
  const body = JSON.parse(text || '{}');
  appendFileSync('/out/openai-requests.jsonl', `${JSON.stringify({ path: request.url, authorised: /^Bearer .+/.test(request.headers.authorization ?? ''), body })}\n`);
  if (process.env.ANSWER === '500') return response.writeHead(500, { 'content-type': 'application/json' }).end('{"error":{"message":"Rehearsed failure","type":"server_error"}}');
  const message = body.input.find((i) => i.role === 'user').content;
  const asked = JSON.parse(typeof message === 'string' ? message : message[0].text);
  const element = asked.elements?.[0];
  const answer = asked.evidence ? investigation(asked) : {
    proposedTests: [{
      title: 'Answer of the stand-in server', objective: 'Shows the way through the real provider code.', testType: asked.focus[0], priority: 'MEDIUM', criterionIds: [asked.criteria[0].id], preconditions: [],
      steps: [step('NAVIGATE', { relativePath: element.page })], expectedAssertions: [step('ASSERT_VISIBLE', { elementRef: element.key, criterionId: asked.criteria[0].id })], ambiguities: [], clarificationQuestions: [],
    }],
  };
  response.writeHead(200, { 'content-type': 'application/json', 'x-request-id': 'req_stand_in' });
  response.end(JSON.stringify({
    id: 'resp_stand_in', object: 'response', created_at: 1797000000, status: 'completed', error: null, incomplete_details: null, instructions: null, metadata: {}, model: body.model,
    output: [{ type: 'message', id: 'msg_stand_in', status: 'completed', role: 'assistant', content: [{ type: 'output_text', text: process.env.ANSWER === 'malformed' ? '{"proposedTests": [' : JSON.stringify(answer), annotations: [], logprobs: [] }] }],
    parallel_tool_calls: true, temperature: null, top_p: null, tool_choice: 'auto', tools: [], store: false,
    usage: { input_tokens: 1000, input_tokens_details: { cached_tokens: 0 }, output_tokens: 200, output_tokens_details: { reasoning_tokens: 0 }, total_tokens: 1200 },
  }));
}).listen(9099, '127.0.0.1');
