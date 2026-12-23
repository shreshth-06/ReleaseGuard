import { act, cleanup, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { afterEach, beforeAll, expect, test, vi } from 'vitest';
import type { Artifact, Classification, Role, StepResult, TestCaseRow, TestResult, TestRun, TestRunCase, TestRunDetail } from './api';
import { environment, me, paged, project, refusal, serve, show, type Answer } from './testing';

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

const run: TestRun = {
  id: 'n1', displayKey: 'SHOP-RUN-001', project: { id: 'p1', projectKey: 'SHOP', name: 'BuggyShop' }, environment: { id: 'e1', name: 'QA' }, status: 'FAILED', errorCode: null, cancelRequested: false,
  counts: { total: 2, queued: 0, running: 0, passed: 1, failed: 1, error: 0, timedOut: 0, skipped: 0, cancelled: 0 }, trigger: 'MANUAL', regressionFor: null, rerunOf: null, startedBy: { id: 'u1', displayName: 'Test Lead' }, queuedAt: at, startedAt: at, completedAt: at, durationMs: 65_000,
};
const failed: TestRunCase = {
  resultId: 'x1', testCaseId: 't1', testCaseVersionId: 'v1', displayKey: 'SHOP-TC-001', title: 'Coupon applies once', versionNumber: 2, sequence: 1, status: 'FAILED', attempts: 1, passedOnRetry: false,
  failureSummary: 'Step A1: The page shows something else. Expected: Says “$90.00”. Actual: $81.00.', startedAt: at, completedAt: at, durationMs: 4200,
};
const retried: TestRunCase = { ...failed, resultId: 'x2', testCaseId: 't2', displayKey: 'SHOP-TC-002', title: 'Stock is shown', status: 'PASSED', attempts: 2, passedOnRetry: true, failureSummary: 'Step A1: No element matches.' };
const detail: TestRunDetail = {
  summary: run, settings: { browser: 'CHROMIUM', executionMode: 'SEQUENTIAL', retryCount: 1, stepTimeoutSeconds: 15, overallTimeoutSeconds: 900, captureScreenshots: true, captureTrace: true, captureConsoleNetworkSummary: true },
  runNote: 'After the fix', buildLabel: '1.0.0+BUG-04', environmentVersion: 1, workerVersion: '0.1.0', notice: null, reasons: {}, cases: [failed, retried],
};
const artifact = (id: string, type: Artifact['type'], change: Partial<Artifact> = {}): Artifact => ({
  id, resultId: 'x1', runId: 'n1', attempt: 1, type, state: 'STORED', scanStatus: 'PASSED', reasonCode: null, stepKey: 'A1', fileName: `${id}.bin`, contentType: 'image/png', sizeBytes: 2048, sha256: 'sha256:0', createdAt: at, ...change,
});
const classified: Classification = {
  attempt: 1, status: 'COMPLETED', category: 'APPLICATION_BUG', score: 0.7123, reason: 'SCORE_REACHED_THRESHOLD', modelVersion: 'failure-classifier-1', signals: ['Error: ASSERTION_MISMATCH', 'Console errors: 0'],
  flakiness: { status: 'CALCULATED', comparableRuns: 6, passes: 4, failures: 2, riskScore: 0.6, flaky: true }, requestedAt: at, completedAt: at,
};
const result: TestResult = {
  classification: classified, investigations: [], bugs: [],
  result: failed, run: { id: 'n1', displayKey: 'SHOP-RUN-001', status: 'FAILED' },
  attempts: [{ attempt: 1, status: 'FAILED', startedAt: at, completedAt: at, durationMs: 4200, errorType: 'ASSERTION_MISMATCH', errorMessage: failed.failureSummary, signals: {}, artifacts: [artifact('shot', 'SCREENSHOT'), artifact('trace', 'TRACE_ZIP', { state: 'DISCARDED', scanStatus: 'SECRET_FOUND', reasonCode: 'SECRET_FOUND' }), artifact('log', 'CONSOLE_LOG', { stepKey: null })] }],
};
const steps: StepResult[] = [
  { attempt: 1, stepKey: 'S1', sequence: 1, action: 'NAVIGATE', locator: null, status: 'PASSED', startedAt: at, durationMs: 120, expected: 'Opens /cart', actual: 'Status 200 at /cart', errorType: null, errorMessage: null, locatorMatchCount: null },
  { attempt: 1, stepKey: 'A1', sequence: 2, action: 'ASSERT_TEXT', locator: 'TEST_ID “total”', status: 'FAILED', startedAt: at, durationMs: 4000, expected: 'Says “$90.00”', actual: '$81.00', errorType: 'ASSERTION_MISMATCH', errorMessage: 'The page shows something else.', locatorMatchCount: 1 },
];
const approved: TestCaseRow = {
  id: 't1', displayKey: 'SHOP-TC-001', title: 'Coupon applies once', project: { id: 'p1', projectKey: 'SHOP', name: 'BuggyShop', status: 'ACTIVE' }, requirement: null, testType: 'FUNCTIONAL', priority: 'HIGH', status: 'APPROVED', versionNumber: 2, versionId: 'v1', source: 'MANUAL', simulated: false, updatedAt: at, version: 5,
};
const reached = { ...project, environments: [{ ...environment, lastCheck: { id: 'c1', status: 'SUCCEEDED' as const, diagnosticCode: null, buildLabel: null, environmentVersion: 1, createdAt: at, completedAt: at } }] };
const list = { ...paged([run]), counts: { FAILED: 1, RUNNING: 2, ERROR: 1, TIMED_OUT: 3 }, people: [{ id: 'u1', displayName: 'Test Lead' }] };
const world = (role: Role = 'ADMIN', extra: Parameters<typeof serve>[0] = {}) =>
  serve({
    'GET /auth/me': [200, me(role)] as Answer, 'GET /projects': [200, paged([reached])], 'GET /test-cases': [200, paged([approved])], 'GET /test-runs': [200, list], 'GET /test-runs/n1': [200, detail],
    'GET /test-results/x1': [200, result], 'GET /test-results/x1/steps': [200, steps], ...extra,
  });

test('the list shows every run, its numbers and filters that go to the server', async () => {
  const calls = world();
  const { container } = show('/executions');
  const row = (await screen.findByRole('link', { name: 'SHOP-RUN-001' })).closest('tr')!;
  expect(within(row).getByText('1 min 5 s')).toBeTruthy();
  expect(screen.getByRole('list', { name: 'Runs by status' }).textContent).toBe('0 Queued2 Running0 Passed1 Failed4 Error or timed out');
  await user.selectOptions(screen.getByLabelText('Status'), 'TIMED_OUT');
  await user.selectOptions(screen.getByLabelText('Started by'), 'u1');
  await waitFor(() => expect(calls.at(-1)?.path).toBe('/test-runs?status=TIMED_OUT&startedBy=u1'));
  expect(screen.getByRole('link', { name: 'Export CSV' }).getAttribute('href')).toBe('/api/v1/test-runs/export?status=TIMED_OUT&startedBy=u1');
  await clean(container);
});

test('viewers read runs but cannot start, cancel or repeat one', async () => {
  world('VIEWER');
  show('/executions');
  await screen.findByRole('link', { name: 'SHOP-RUN-001' });
  expect(screen.queryByRole('link', { name: 'New test run' })).toBeNull();
  cleanup();
  show('/executions/n1');
  await screen.findByRole('heading', { name: 'SHOP-RUN-001' });
  expect(screen.queryByRole('button', { name: 'Run again' })).toBeNull();
  expect(screen.queryByRole('button', { name: 'Investigate with AI' })).toBeNull();
  expect(await screen.findByText('Nobody has looked into this failure yet.')).toBeTruthy();
  cleanup();
  show('/executions/new');
  expect(await screen.findByText('You do not have access to this')).toBeTruthy();
});

test('a new run sends the agreed defaults, and a lost answer is repeated with the same key', async () => {
  let tries = 0;
  const calls = world('DEVELOPER', { 'POST /test-runs': () => (++tries === 1 ? new Error('cut') : [202, { runId: 'n1' }]) });
  const { container } = show('/executions/new?projectId=p1&environmentId=e1&test=v1');
  expect(((await screen.findByRole('checkbox', { name: /SHOP-TC-001/ })) as HTMLInputElement).checked).toBe(true);
  await clean(container);
  await click('Start run');
  expect((await screen.findByRole('alert')).textContent).toContain('did not answer');
  await click('Start run');
  await screen.findByRole('heading', { name: 'SHOP-RUN-001' });
  const sent = calls.filter((c) => c.method === 'POST');
  expect(sent[0]!.body).toEqual({
    projectId: 'p1', environmentId: 'e1', testCaseVersionIds: ['v1'], browser: 'CHROMIUM', executionMode: 'SEQUENTIAL', retryCount: 1, stepTimeoutSeconds: 15, overallTimeoutSeconds: 900,
    captureScreenshots: true, captureTrace: true, captureConsoleNetworkSummary: true, runNote: '',
  });
  expect(sent[0]!.headers['Idempotency-Key']).toMatch(/^[0-9a-f]{32}$/);
  expect(sent[1]!.headers['Idempotency-Key']).toBe(sent[0]!.headers['Idempotency-Key']);
  expect(calls.find((c) => c.path.startsWith('/test-cases'))!.path).toBe('/test-cases?projectId=p1&environmentId=e1&status=APPROVED&size=100&sort=displayKey');
});

test('a changed request gets a new key, and Core’s reasons are shown', async () => {
  const calls = world('ADMIN', { 'POST /test-runs': [422, refusal('TEST_NOT_RUNNABLE', 'Some of these tests cannot run.', [{ field: 'testCaseVersionIds[0]', code: 'X', message: 'SHOP-TC-001: only an approved version can run.' }])] });
  show('/executions/new?projectId=p1');
  await screen.findByRole('checkbox', { name: /SHOP-TC-001/ });
  await click('Start run');
  expect((await screen.findByRole('alert')).textContent).toBe('Choose at least one test.');
  expect(document.activeElement?.textContent).toBe('Choose at least one test.');
  await user.clear(screen.getByLabelText('Run time limit, in minutes'));
  await user.type(screen.getByLabelText('Run time limit, in minutes'), '31');
  await click('Choose all shown');
  await click('Start run');
  expect(await screen.findByText('Use a whole number from 1 to 30.')).toBeTruthy();
  await user.clear(screen.getByLabelText('Run time limit, in minutes'));
  await user.type(screen.getByLabelText('Run time limit, in minutes'), '5');
  await click('Start run');
  expect((await screen.findAllByText(/only an approved version can run/)).length).toBeGreaterThan(0);
  await user.selectOptions(screen.getByLabelText('Retries'), '2');
  await click('Start run');
  await waitFor(() => expect(calls.filter((c) => c.method === 'POST')).toHaveLength(2));
  const [a, b] = calls.filter((c) => c.method === 'POST');
  expect(a!.headers['Idempotency-Key']).not.toBe(b!.headers['Idempotency-Key']);
});

test('an environment that was not reached says so before the start', async () => {
  world('ADMIN', { 'GET /projects': [200, paged([project])] });
  show('/executions/new?projectId=p1');
  expect(await screen.findByText(/has to be reached once/)).toBeTruthy();
  expect(screen.getByRole('button', { name: 'Check connection' })).toBeTruthy();
});

test('a failed run explains what was seen, and shows evidence and what was withheld', async () => {
  world();
  const { container } = show('/executions/n1');
  const table = await screen.findByRole('table', { name: 'Steps of try 1, SHOP-TC-001' });
  expect(within(table).getByText('$81.00')).toBeTruthy();
  expect(screen.getByRole('link', { name: /Screenshot at A1/ }).getAttribute('href')).toBe('/api/v1/artifacts/shot/download');
  expect(screen.getByRole('link', { name: 'Console log' })).toBeTruthy();
  expect(screen.queryByRole('link', { name: /Browser trace/ })).toBeNull();
  expect(screen.getByText(/Withheld by the security scan/)).toBeTruthy();
  expect(screen.getByText(/2 tries/).textContent).toContain('passed on a retry');
  expect(screen.getByText('1.0.0+BUG-04')).toBeTruthy();
  expect(screen.getByRole('button', { name: 'Investigate with AI' })).toBeTruthy();
  await clean(container);
});

test('a running run is read again when Core says that something changed, and can be cancelled', async () => {
  const listeners: (() => void)[] = [];
  let closed = 0;
  vi.stubGlobal('EventSource', class {
    constructor(readonly url: string) {}
    addEventListener = (_: string, f: () => void) => listeners.push(f);
    close = () => closed++;
  });
  let state: TestRunDetail = { ...detail, summary: { ...run, status: 'RUNNING', completedAt: null, durationMs: null }, cases: [{ ...failed, status: 'RUNNING', failureSummary: null }] };
  const calls = world('ADMIN', {
    'GET /test-runs/n1': () => [200, state],
    'POST /test-runs/n1/cancel': () => {
      state = { ...state, summary: { ...state.summary, cancelRequested: true } };
      return [202, state];
    },
  });
  show('/executions/n1');
  expect(await screen.findByText('Running. This page updates by itself.')).toBeTruthy();
  const before = calls.filter((c) => c.path === '/test-runs/n1').length;
  act(() => listeners.forEach((f) => (f(), f())));
  await waitFor(() => expect(calls.filter((c) => c.path === '/test-runs/n1').length).toBe(before + 1));
  await click('Cancel run');
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Cancel run' }));
  expect(await screen.findByText('Cancelling…')).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Cancel run' })).toBeNull();
  state = { ...state, summary: { ...state.summary, status: 'CANCELLED', completedAt: at } };
  act(() => listeners.forEach((f) => f()));
  expect(await screen.findByText(/^Cancelled\./)).toBeTruthy();
  await waitFor(() => expect(closed).toBeGreaterThan(0));
});

test.each([
  ['MESSAGING_UNAVAILABLE', 'QUEUED', null, /Kafka cannot be reached/],
  ['WAITING_FOR_WORKER', 'QUEUED', null, /longer than usual/],
  [null, 'ERROR', 'WORKER_LOST', /stopped answering/],
  [null, 'ERROR', 'REQUEST_LOST', /never started it/],
  [null, 'ERROR', 'CONNECTION_FAILED', /did not accept a connection/],
] as const)('%s %s %s is explained', async (notice, status, errorCode, text) => {
  world('ADMIN', { 'GET /test-runs/n1': [200, { ...detail, notice, summary: { ...run, status, errorCode }, cases: [{ ...failed, status: 'QUEUED', attempts: 0, failureSummary: null }] }] });
  show('/executions/n1');
  expect(await screen.findByText(text)).toBeTruthy();
});

test('run again makes a new run with its own key', async () => {
  const calls = world('QA_ENGINEER', { 'POST /test-runs/n1/rerun': [202, { runId: 'n1' }] });
  show('/executions/n1');
  await click('Run again');
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Run again' }));
  await waitFor(() => expect(calls.find((c) => c.path === '/test-runs/n1/rerun')?.headers['Idempotency-Key']).toMatch(/^[0-9a-f]{32}$/));
});

test('an approved test leads to a new run, and a project shows its latest one', async () => {
  world('ADMIN', { 'GET /projects': [200, paged([{ ...reached, latestRun: { id: 'n1', displayKey: 'SHOP-RUN-001', status: 'FAILED', queuedAt: at } }])] });
  show('/projects');
  expect((await screen.findByRole('link', { name: 'SHOP-RUN-001' })).getAttribute('href')).toBe('/executions/n1');
});

const suggestion = () => screen.findByRole('region', { name: 'Suggested cause of SHOP-TC-001' });
const answering = (classification: Classification | null, role: Role = 'ADMIN') => world(role, { 'GET /test-results/x1': [200, { ...result, classification }] });

test('a suggested cause is shown apart from the observation, with its limits and the flaky rule', async () => {
  world('VIEWER');
  const { container } = show('/executions/n1');
  const part = await suggestion();
  expect(part.textContent).toContain('Application bug Model score 0.71, which is not a probability. In our tests with new kinds of faults, only about half');
  expect(part.textContent).toContain('Flaky test: 4 passed and 2 failed in the latest 6 comparable runs.');
  expect(part.textContent).toContain('Error: ASSERTION_MISMATCH');
  expect(part.textContent).not.toMatch(/\d ?%/);
  expect(within(part).queryByText(/Observed/)).toBeNull();
  expect(within(part).queryByRole('button')).toBeNull();
  await clean(container);
});

test('unknown gives no score, and a short or one-sided history is not called flaky', async () => {
  answering({ ...classified, category: 'UNKNOWN', score: 0.41, reason: 'SCORE_BELOW_THRESHOLD', flakiness: { status: 'INSUFFICIENT_HISTORY', comparableRuns: 4, passes: 2, failures: 2, riskScore: null, flaky: false } });
  show('/executions/n1');
  let part = await suggestion();
  expect(part.textContent).toContain('Unknown The evidence is not clear enough');
  expect(part.textContent).not.toContain('0.41');
  expect(part.textContent).toContain('too little history: 4 comparable runs, at least 5 are needed');
  cleanup();
  answering({ ...classified, category: 'UNKNOWN', reason: 'UNSUPPORTED_ERROR', flakiness: { status: 'CALCULATED', comparableRuns: 5, passes: 0, failures: 5, riskScore: 0, flaky: false } });
  show('/executions/n1');
  part = await suggestion();
  expect(part.textContent).toContain('does not know this kind of error');
  expect(part.textContent).toContain('Not flaky: 0 passed and 5 failed');
});

test('a missing answer can be asked for again, and the answer appears by itself', async () => {
  const none = { ...classified, category: null, score: null, reason: null, modelVersion: null, signals: [], flakiness: null, completedAt: null };
  let current: Classification | null = { ...none, status: 'FAILED' };
  const calls = world('QA_ENGINEER', {
    'GET /test-results/x1': () => [200, { ...result, classification: current }],
    'POST /test-results/x1/classification': () => [202, (current = { ...none, status: 'PENDING' })],
  });
  show('/executions/n1');
  expect((await suggestion()).textContent).toContain('No suggestion arrived in time');
  await click('Ask again');
  await waitFor(async () => expect((await suggestion()).textContent).toContain('Being worked out'));
  expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
  expect(screen.queryByRole('button', { name: 'Ask again' })).toBeNull();
  current = classified;
  await waitFor(async () => expect((await suggestion()).textContent).toContain('Application bug'), { timeout: 6000 });
}, 10_000);

test('an older result can be classified, but not by a viewer', async () => {
  answering(null, 'VIEWER');
  show('/executions/n1');
  expect((await suggestion()).textContent).toContain('was not classified');
  expect(screen.queryByRole('button', { name: 'Ask for a suggestion' })).toBeNull();
  cleanup();
  world('DEVELOPER', { 'GET /test-results/x1': [200, { ...result, classification: null }], 'POST /test-results/x1/classification': [409, refusal('NOTHING_TO_CLASSIFY', 'This result has no recorded failure to classify.')] });
  show('/executions/n1');
  await click('Ask for a suggestion');
  expect((await screen.findByRole('alert')).textContent).toContain('no recorded failure');
});
