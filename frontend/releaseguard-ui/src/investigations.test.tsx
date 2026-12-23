import { cleanup, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { afterEach, beforeAll, expect, test, vi } from 'vitest';
import type { Analysis, Bug, BugDetail, BugDraft, Investigation, InvestigationDetail, Role, TestResult, TestRunDetail } from './api';
import { me, paged, project, refusal, requirement, serve, show, type Answer } from './testing';

beforeAll(() => {
  HTMLDialogElement.prototype.showModal ??= function (this: HTMLDialogElement) {
    this.open = true;
  };
  HTMLDialogElement.prototype.close ??= function (this: HTMLDialogElement) {
    this.open = false;
  };
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});
const user = userEvent.setup();
const click = async (name: string | RegExp) => user.click(await screen.findByRole('button', { name }));
const clean = async (container: Element) => expect((await axe.run(container, { rules: { 'color-contrast': { enabled: false } } })).violations).toEqual([]);
const at = '2026-12-20T20:00:00Z';
const shop = { id: 'p1', projectKey: 'SHOP', name: 'BuggyShop' };
const testRef = { id: 't1', displayKey: 'SHOP-TC-001', title: 'Coupon applies once', versionNumber: 2 };

const row: Investigation = {
  id: 'i1', displayKey: 'SHOP-INV-001', project: shop, run: { id: 'n1', displayKey: 'SHOP-RUN-001' }, resultId: 'x1', attempt: 1, test: testRef, status: 'READY_FOR_REVIEW', errorCode: null,
  modelCategory: 'TEST_SCRIPT_ERROR', modelScore: 0.7123, outcome: 'HYPOTHESES', probableCategory: 'APPLICATION_BUG', simulated: true, requestedBy: 'Test Lead', createdAt: at, completedAt: at, decision: null, version: 3,
};
const analysis: Analysis = {
  outcome: 'HYPOTHESES', summary: 'The total is lower than the test expects.', summaryEvidenceIds: ['E2'], observedFacts: [{ text: 'The total showed $81.00.', evidenceIds: ['E2'] }], probableCategory: 'APPLICATION_BUG',
  hypotheses: [{ text: 'The discount may be taken twice.', confidenceLabel: 'MEDIUM', supportingEvidenceIds: ['E1', 'E2'], contradictingEvidenceIds: ['E3'], unknowns: ['The code was not seen.'] }],
  recommendedChecks: ['Apply the coupon by hand.'], limitations: ['Pictures were not part of the evidence.'],
  draftBug: { title: 'The coupon is taken off twice', observedBehaviour: 'The total is $81.00 after one coupon.', expectedBehaviour: 'The total is $90.00 after one coupon.', evidenceIds: ['E2'] },
};
const detail: InvestigationDetail = {
  summary: row, recorded: { resultStatus: 'FAILED', attempts: 1, failureSummary: 'Expected $90.00. Actual: $81.00.', environment: 'QA', browser: 'CHROMIUM' },
  use: { provider: 'fake', model: 'simulated', promptVersion: 'investigate.v1', calls: 1, inputTokens: null, outputTokens: null, estimatedCostUsd: null },
  evidence: [
    { id: 'E1', kind: 'TEST', source: 'PERSON', text: 'The approved test: Coupon applies once.', artifactId: null },
    { id: 'E2', kind: 'STEP', source: 'BROWSER', text: 'A1 ASSERT_TEXT failed. Observed: <img src=x onerror=alert(1)> $81.00', artifactId: 'log' },
    { id: 'E3', kind: 'CLASSIFICATION', source: 'MODEL', text: 'The model suggests TEST_SCRIPT_ERROR.', artifactId: null },
  ],
  analysis, bug: null,
};
const run = {
  summary: { id: 'n1', displayKey: 'SHOP-RUN-001', project: shop, environment: { id: 'e1', name: 'QA' }, status: 'FAILED' }, reasons: {}, cases: [{ resultId: 'x1', testCaseVersionId: 'v1' }],
} as unknown as TestRunDetail;
const bug: Bug = {
  id: 'b1', displayKey: 'SHOP-BUG-001', title: 'The coupon is taken off twice', project: shop, severity: 'HIGH', priority: 'MEDIUM', status: 'OPEN', fixDecision: null, assignee: { id: 'u1', displayName: 'Test Lead' }, test: testRef, createdBy: 'Test Lead', createdAt: at, updatedAt: at, version: 4,
};
const bugDetail: BugDetail = {
  summary: bug, observedBehaviour: 'The total is $81.00.', expectedBehaviour: 'The total is $90.00.', reproductionSteps: ['Open /cart', 'Apply SAVE10'], requirement: { id: 'r1', displayKey: 'SHOP-REQ-001', title: 'Coupons' }, run: row.run, resultId: 'x1',
  place: { environment: 'QA', browser: 'CHROMIUM', buildLabel: '1.0.0', configurationVersion: 1 }, investigation: { id: 'i1', displayKey: 'SHOP-INV-001', causeConfirmed: false, simulated: true },
  evidence: [{ id: 'shot', type: 'SCREENSHOT', fileName: 'a1.png', stepKey: 'A1' }], history: [{ from: null, to: 'OPEN', by: 'Test Lead', at, note: null }], notes: [], fix: { state: 'NOT_RESOLVED', checks: [] },
};
const draft: BugDraft = {
  resultId: 'x1', project: shop, run: row.run, test: testRef, title: 'SHOP-TC-001 does not pass', observedBehaviour: 'Recorded: $81.00', expectedBehaviour: 'Expected: $90.00', reproductionSteps: ['Open /cart', 'Apply SAVE10'], place: bugDetail.place!,
  evidence: [{ id: 'shot', type: 'SCREENSHOT', fileName: 'a1.png', stepKey: 'A1' }, { id: 'log', type: 'CONSOLE_LOG', fileName: 'c.txt', stepKey: null }, { id: 'trace', type: 'TRACE_ZIP', fileName: 't.zip', stepKey: null }],
};
const people = [{ id: 'u1', displayName: 'Test Lead' }, { id: 'u2', displayName: 'Dev Two' }];
const world = (role: Role = 'ADMIN', extra: Parameters<typeof serve>[0] = {}) =>
  serve({
    'GET /auth/me': [200, me(role)] as Answer, 'GET /projects': [200, paged([project])], 'GET /test-runs/n1': [200, run],
    'GET /investigations': [200, { ...paged([row]), counts: { awaitingReview: 4, applicationBug: 3, testScriptError: 2, environmentOrNetwork: 1, unknown: 5 } }], 'GET /investigations/i1': [200, detail],
    'GET /bugs': [200, { ...paged([bug]), counts: { open: 4, inProgress: 3, resolved: 2, highOrCritical: 1 }, people }], 'GET /bugs/b1': [200, bugDetail], 'GET /test-results/x1/bug-draft': [200, draft], ...extra,
  });
const sent = (calls: ReturnType<typeof serve>) => calls.filter((c) => c.method !== 'GET');

test('the queue keeps the model and the AI apart and filters on the server', async () => {
  const calls = world();
  const { container } = show('/investigations');
  const line = (await screen.findByRole('link', { name: 'SHOP-INV-001' })).closest('tr')!;
  expect([...line.querySelectorAll('td')].map((c) => c.textContent).slice(2, 5)).toEqual(['Test script error score 0.71', 'Application bug', 'Ready for review']);
  expect(screen.getByRole('list', { name: 'Investigations' }).textContent).toBe('4 Awaiting review3 Application bug2 Test script error1 Environment or network5 Unknown');
  await user.selectOptions(screen.getByLabelText('Status'), 'FAILED');
  await user.selectOptions(screen.getByLabelText('Model suggestion'), 'UNKNOWN');
  await waitFor(() => expect(calls.at(-1)?.path).toBe('/investigations?status=FAILED&category=UNKNOWN'));
  await clean(container);
});

test('facts, model, AI and person are four separate parts, and every claim leads to its evidence', async () => {
  world();
  const { container } = show('/investigations/i1');
  const facts = await screen.findByRole('region', { name: 'Recorded facts' });
  const model = screen.getByRole('region', { name: 'Suggestion of the classification model' });
  const ai = screen.getByRole('region', { name: 'Hypotheses of the AI, not confirmed' });
  const person = screen.getByRole('region', { name: 'Decision of a person' });
  expect(facts.textContent).not.toContain('twice');
  expect(model.textContent).toContain('Model score 0.71, which is not a probability');
  expect(within(ai).getByRole('heading', { name: 'Possibly: Application bug' })).toBeTruthy();
  expect(ai.textContent).toContain('No real AI was asked');
  const hypothesis = within(ai).getByRole('article', { name: 'Hypothesis 1' });
  expect(within(hypothesis).getAllByRole('link').map((a) => a.getAttribute('href'))).toEqual(['#E1', '#E2', '#E3']);
  expect(hypothesis.textContent).toContain('Speaks against itE3');
  expect(within(person).getByRole('heading', { name: 'Not decided yet' })).toBeTruthy();
  for (const a of within(ai).getAllByRole('link')) expect(container.querySelector(a.getAttribute('href')!)).toBeTruthy();
  expect(container.querySelector('#E2')!.textContent).toContain('<img src=x');
  expect(container.querySelector('#E2 img')).toBeNull();
  expect(screen.queryByRole('link', { name: 'Create bug report' })).toBeNull();
  expect((await screen.findByRole('link', { name: 'Run this test again' })).getAttribute('href')).toBe('/executions/new?projectId=p1&environmentId=e1&test=v1');
  await clean(container);
});

test('a person has to name the confirmed cause; the suggestion is never chosen in advance', async () => {
  const calls = world('QA_ENGINEER', { 'POST /investigations/i1/review': [200, detail] });
  show('/investigations/i1');
  await click('Save decision');
  expect(screen.getByRole('alert').textContent).toBe('Choose one.');
  await user.click(screen.getByLabelText('I know the cause and confirm it'));
  expect((screen.getByLabelText('Confirmed cause') as HTMLSelectElement).value).toBe('');
  await user.type(screen.getByLabelText('Conclusion'), 'too short');
  await click('Save decision');
  expect(screen.getByText('Choose the cause.')).toBeTruthy();
  expect(screen.getByText('Use at least 10 characters.')).toBeTruthy();
  expect(sent(calls)).toEqual([]);
  await user.selectOptions(screen.getByLabelText('Confirmed cause'), 'APPLICATION_BUG');
  await user.type(screen.getByLabelText('Conclusion'), ', now long enough');
  await click('Save decision');
  await waitFor(() => expect(sent(calls)).toHaveLength(1));
  expect(sent(calls)[0]!.body).toEqual({ version: 3, causeConfirmed: true, category: 'APPLICATION_BUG', conclusion: 'too short, now long enough' });
});

test('an investigation can be reviewed with an open cause, or dismissed with a reason', async () => {
  const calls = world('ADMIN', { 'POST /investigations/i1/review': [409, refusal('STALE_UPDATE', 'Someone else changed this.')], 'POST /investigations/i1/dismiss': [200, detail] });
  show('/investigations/i1');
  await user.click(await screen.findByLabelText('Reviewed, but the cause stays open'));
  await click('Save decision');
  expect(await screen.findByText('Someone else changed this.')).toBeTruthy();
  await user.click(screen.getByLabelText('Dismiss: this investigation does not help'));
  await user.type(screen.getByLabelText('Reason'), 'It misses the point.');
  await click('Dismiss');
  await waitFor(() => expect(sent(calls)).toHaveLength(2));
  expect(sent(calls).map((c) => c.body)).toEqual([{ version: 3, causeConfirmed: false, category: null, conclusion: null }, { version: 3, reason: 'It misses the point.' }]);
});

test('without enough evidence no cause is named', async () => {
  world('ADMIN', { 'GET /investigations/i1': [200, { ...detail, summary: { ...row, modelCategory: null, modelScore: null, outcome: 'INSUFFICIENT_EVIDENCE' }, analysis: { ...analysis, outcome: 'INSUFFICIENT_EVIDENCE', probableCategory: 'UNKNOWN', hypotheses: [], draftBug: null } }] });
  show('/investigations/i1');
  expect(await screen.findByRole('heading', { name: 'The evidence is not enough to name a cause' })).toBeTruthy();
  expect(screen.getByText('No classification was available.')).toBeTruthy();
  expect(screen.queryByText(/Possibly/)).toBeNull();
});

test('a failed investigation says why and can be tried again', async () => {
  const calls = world('ADMIN', { 'GET /investigations/i1': [200, { ...detail, summary: { ...row, status: 'FAILED', errorCode: 'AI_INVALID_ANSWER', outcome: null, probableCategory: null }, analysis: null }], 'POST /investigations/i1/retry': [429, refusal('INVESTIGATION_LIMIT', 'You can ask for 10 investigations per hour.')] });
  show('/investigations/i1');
  expect((await screen.findByText(/named evidence that does not exist/)).getAttribute('role')).toBe('status');
  expect(screen.queryByRole('region', { name: /Hypotheses/ })).toBeNull();
  await click('Try again');
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Try again' }));
  expect(await screen.findByText('You can ask for 10 investigations per hour.')).toBeTruthy();
  expect(sent(calls)[0]!.path).toBe('/investigations/i1/retry');
});

test('an unknown cause is never shown as a suggestion with a score', async () => {
  world('ADMIN', { 'GET /investigations/i1': [200, { ...detail, summary: { ...row, modelCategory: 'UNKNOWN', modelScore: 0.52 } }] });
  show('/investigations/i1');
  const model = await screen.findByRole('region', { name: 'Suggestion of the classification model' });
  expect(model.textContent).toContain('The evidence was not clear enough for the model.');
  expect(model.textContent).not.toContain('0.52');
});

test('viewers read investigations and bugs but decide and report nothing', async () => {
  world('VIEWER');
  show('/investigations/i1');
  expect(await screen.findByText('Somebody with write access has to review this.')).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Save decision' })).toBeNull();
  cleanup();
  show('/bugs/b1');
  await screen.findByRole('heading', { name: 'SHOP-BUG-001' });
  for (const name of ['Change status', 'Add note']) expect(screen.queryByRole('button', { name })).toBeNull();
  expect(screen.queryByRole('link', { name: 'Edit' })).toBeNull();
  cleanup();
  show('/bugs/new?resultId=x1');
  expect(await screen.findByText('You do not have access to this')).toBeTruthy();
});

test('a reviewed investigation fills the bug form, and only what the person sends is filed', async () => {
  const reviewed = { ...detail, summary: { ...row, status: 'REVIEWED', decision: { by: 'Test Lead', at, dismissReason: null, causeConfirmed: true, category: 'APPLICATION_BUG', conclusion: 'Found it in the code.' } } };
  const calls = world('ADMIN', { 'GET /investigations/i1': [200, reviewed], 'POST /investigations/i1/create-bug': [201, bugDetail] });
  const { container } = show('/investigations/i1');
  expect(await screen.findByRole('heading', { name: 'Cause confirmed: Application bug' })).toBeTruthy();
  await user.click(screen.getByRole('link', { name: 'Create bug report' }));
  const title = (await screen.findByLabelText('Title')) as HTMLInputElement;
  expect(title.value).toBe('The coupon is taken off twice');
  expect((screen.getByLabelText('Steps to reproduce') as HTMLTextAreaElement).value).toBe('Open /cart\nApply SAVE10');
  expect(screen.getAllByRole('checkbox').map((c) => (c as HTMLInputElement).checked)).toEqual([true, true, false]);
  expect(screen.getByText(/you are the one who reports it/)).toBeTruthy();
  await clean(container);
  await click('Report bug');
  expect(screen.getByText('Choose a severity.')).toBeTruthy();
  await user.clear(title);
  await user.type(title, 'One coupon is taken off twice');
  await user.selectOptions(screen.getByLabelText('Severity'), 'HIGH');
  await user.selectOptions(screen.getByLabelText('Priority'), 'MEDIUM');
  await user.selectOptions(await screen.findByLabelText(/Assignee/), 'u2');
  await click('Report bug');
  await screen.findByRole('heading', { name: 'SHOP-BUG-001' });
  expect(sent(calls)).toHaveLength(1);
  expect(sent(calls)[0]).toMatchObject({
    path: '/investigations/i1/create-bug',
    body: { title: 'One coupon is taken off twice', severity: 'HIGH', priority: 'MEDIUM', observedBehaviour: 'The total is $81.00 after one coupon.', expectedBehaviour: 'The total is $90.00 after one coupon.', reproductionSteps: ['Open /cart', 'Apply SAVE10'], assigneeId: 'u2', evidence: ['shot', 'log'] },
  });
});

test('a bug without a run needs a project and nothing more about its origin', async () => {
  const calls = world('DEVELOPER', { 'POST /bugs': [201, bugDetail], 'GET /requirements': [200, paged([requirement])] });
  show('/bugs/new');
  await user.type(await screen.findByLabelText('Title'), 'Typo on the start page');
  await user.type(screen.getByLabelText('Observed behaviour'), 'The heading says Wellcome.');
  await user.type(screen.getByLabelText('Steps to reproduce'), 'Open the start page');
  await user.selectOptions(screen.getByLabelText('Severity'), 'LOW');
  await user.selectOptions(screen.getByLabelText('Priority'), 'LOW');
  await click('Report bug');
  expect(screen.getByText('Choose a project.')).toBeTruthy();
  await user.selectOptions(screen.getByLabelText('Project'), 'p1');
  await screen.findByRole('option', { name: 'SHOP-REQ-001: Checkout discount' });
  await user.selectOptions(screen.getByLabelText(/Requirement/), 'r1');
  await click('Report bug');
  await waitFor(() => expect(sent(calls)).toHaveLength(1));
  expect(sent(calls)[0]!.body).toEqual({ projectId: 'p1', requirementId: 'r1', title: 'Typo on the start page', severity: 'LOW', priority: 'LOW', observedBehaviour: 'The heading says Wellcome.', expectedBehaviour: null, reproductionSteps: ['Open the start page'], assigneeId: null });
});

test('the bug list and a bug show state, origin and history, and changes follow the allowed steps', async () => {
  const calls = world('ADMIN', { 'POST /bugs/b1/transitions': [200, bugDetail], 'POST /bugs/b1/notes': [201, bugDetail], 'PATCH /bugs/b1': [200, bugDetail] });
  const list = show('/bugs');
  await user.click(await screen.findByRole('link', { name: 'SHOP-BUG-001' }));
  expect(await screen.findByText('cause not confirmed', { exact: false })).toBeTruthy();
  await clean(list.container);
  const status = screen.getByLabelText('New status');
  expect([...status.querySelectorAll('option')].map((o) => o.textContent)).toEqual(['In progress', 'Closed early, as an administrator']);
  await user.selectOptions(status, 'CLOSED');
  await click('Change status');
  expect(screen.getByText('This is required.')).toBeTruthy();
  await user.type(screen.getByLabelText('Reason'), 'Reported twice by mistake');
  await click('Change status');
  await user.type(screen.getByLabelText('New note'), 'Seen again');
  await click('Add note');
  await user.click(screen.getByRole('link', { name: 'Edit' }));
  await user.selectOptions(await screen.findByLabelText('Severity'), 'LOW');
  await click('Save');
  await waitFor(() => expect(sent(calls)).toHaveLength(3));
  expect(sent(calls).map((c) => c.body)).toMatchObject([{ version: 4, status: 'CLOSED', note: 'Reported twice by mistake' }, { text: 'Seen again' }, { version: 4, severity: 'LOW', assigneeId: 'u1' }]);
  expect(sent(calls)[2]!.body).not.toHaveProperty('evidence');
});

test('a developer is not offered the early end', async () => {
  world('DEVELOPER');
  show('/bugs/b1');
  expect([...(await screen.findByLabelText('New status')).querySelectorAll('option')].map((o) => o.textContent)).toEqual(['In progress']);
});

test('a failed result starts an investigation once and lists what came of it', async () => {
  const c = { resultId: 'x1', testCaseId: 't1', testCaseVersionId: 'v1', displayKey: 'SHOP-TC-001', title: 'Coupon', versionNumber: 2, sequence: 1, status: 'FAILED', attempts: 1, passedOnRetry: false, failureSummary: null, startedAt: at, completedAt: at, durationMs: 1 };
  const full = {
    ...run, settings: { browser: 'CHROMIUM', retryCount: 0, stepTimeoutSeconds: 5, overallTimeoutSeconds: 60 }, runNote: '', buildLabel: null, notice: null, cases: [c],
    summary: { ...run.summary, errorCode: null, cancelRequested: false, counts: { total: 1, passed: 0, failed: 1, error: 0, timedOut: 0, skipped: 0, cancelled: 0 }, rerunOf: null, startedBy: people[0], queuedAt: at, startedAt: at, completedAt: at, durationMs: 1 },
  };
  const result = { classification: null, result: c, run: { id: 'n1', displayKey: 'SHOP-RUN-001', status: 'FAILED' }, attempts: [], investigations: [], bugs: [] } as unknown as TestResult;
  const calls = world('ADMIN', { 'GET /test-runs/n1': [200, full], 'GET /test-results/x1': [200, result], 'GET /test-results/x1/steps': [200, []], 'POST /test-results/x1/investigation': [202, row] });
  show('/executions/n1');
  await click('Investigate with AI');
  await screen.findByRole('heading', { name: 'SHOP-INV-001' });
  expect(sent(calls).map((x) => x.path)).toEqual(['/test-results/x1/investigation']);
  cleanup();
  world('ADMIN', { 'GET /test-runs/n1': [200, full], 'GET /test-results/x1': [200, { ...result, investigations: [{ id: 'i1', displayKey: 'SHOP-INV-001', status: 'READY_FOR_REVIEW' }], bugs: [{ id: 'b1', displayKey: 'SHOP-BUG-001', status: 'OPEN' }] }], 'GET /test-results/x1/steps': [200, []] });
  show('/executions/n1');
  expect((await screen.findByRole('link', { name: 'SHOP-BUG-001' })).getAttribute('href')).toBe('/bugs/b1');
  expect(screen.queryByRole('button', { name: 'Investigate with AI' })).toBeNull();
});
