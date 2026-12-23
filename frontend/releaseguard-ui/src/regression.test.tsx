import { cleanup, fireEvent, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { afterEach, expect, test, vi } from 'vitest';
import type { Bug, BugDetail, Dashboard, FixCheck, Recommendation, Recommendations, Role, TestRun } from './api';
import { dashboard, environment, me, paged, project, refusal, requirement, serve, show, type Answer } from './testing';

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});
const user = userEvent.setup();
const click = async (name: string | RegExp) => user.click(await screen.findByRole('button', { name }));
const clean = async (container: Element) => expect((await axe.run(container, { rules: { 'color-contrast': { enabled: false } } })).violations).toEqual([]);
const at = '2026-12-20T20:00:00Z';
const shop = { id: 'p1', projectKey: 'SHOP', name: 'BuggyShop' };

const run: TestRun = {
  id: 'n2', displayKey: 'SHOP-RUN-002', project: shop, environment: { id: 'e1', name: 'QA' }, status: 'PASSED', errorCode: null, cancelRequested: false,
  counts: { total: 2, queued: 0, running: 0, passed: 2, failed: 0, error: 0, timedOut: 0, skipped: 0, cancelled: 0 }, trigger: 'REGRESSION', regressionFor: { type: 'BUG', id: 'b1', displayKey: 'SHOP-BUG-001' },
  rerunOf: null, startedBy: { id: 'u1', displayName: 'Test Lead' }, queuedAt: at, startedAt: at, completedAt: at, durationMs: 4000,
};
const item = (n: number, change: Partial<Recommendation> = {}): Recommendation => ({
  testCaseId: `t${n}`, versionId: `v${n}`, displayKey: `SHOP-TC-00${n}`, title: `Test ${n}`, versionNumber: 1, priority: 'HIGH', testType: 'FUNCTIONAL', requirement: { id: 'r1', displayKey: 'SHOP-REQ-001' },
  reasons: [{ code: 'SAME_CRITERION', text: 'It checks the same criterion of SHOP-REQ-001: AC-01.' }], suggested: true, blocked: null, warnings: [], lastResult: null, stability: { passed: 0, failed: 0, other: 0 }, ...change,
});
const found: Recommendations = {
  source: { type: 'BUG', id: 'b1', displayKey: 'SHOP-BUG-001', title: 'The coupon is taken off twice', status: 'RESOLVED' }, project: shop, environment: { id: 'e1', name: 'QA', status: 'ACTIVE' },
  environments: [{ id: 'e1', name: 'QA', status: 'ACTIVE' }, { id: 'e2', name: 'STAGING', status: 'ACTIVE' }], unrelatedApproved: 3,
  items: [
    item(1, { reasons: [{ code: 'LINKED_TEST', text: 'It is the test linked to SHOP-BUG-001.' }], lastResult: { resultId: 'x1', runId: 'n1', runKey: 'SHOP-RUN-001', status: 'FAILED', buildLabel: '1', at }, stability: { passed: 2, failed: 1, other: 0 } }),
    item(2, { suggested: false, warnings: [{ code: 'UNSTABLE', message: 'It recently passed and failed on the same build, or passed only on a retry.' }] }),
    item(3, { suggested: false, blocked: { code: 'WRONG_ENVIRONMENT', message: 'This test was written for Staging.' } }),
  ],
};
const connected = { ...project, environments: [{ ...environment, lastCheck: { id: 'k', status: 'SUCCEEDED' as const, diagnosticCode: null, createdAt: at, completedAt: at, environmentVersion: 1 } }] };
const bug: Bug = {
  id: 'b1', displayKey: 'SHOP-BUG-001', title: 'The coupon is taken off twice', project: shop, severity: 'HIGH', priority: 'MEDIUM', status: 'RESOLVED', fixDecision: null, assignee: null,
  test: { id: 't1', displayKey: 'SHOP-TC-001', title: 'Test 1', versionNumber: 1 }, createdBy: 'Test Lead', createdAt: at, updatedAt: at, version: 7,
};
const check: FixCheck = {
  run: { id: 'n2', displayKey: 'SHOP-RUN-002', status: 'PASSED' }, environment: 'QA', startedBy: 'Test Lead', startedAt: at, current: true, passed: 2, total: 2, evidence: 'PASSED', findings: [], decision: null,
};
const detail = (fix: BugDetail['fix'], change: Partial<Bug> = {}): BugDetail => ({
  summary: { ...bug, ...change }, observedBehaviour: 'Observed', expectedBehaviour: null, reproductionSteps: ['Open /cart'], requirement: null, run: null, resultId: null, place: null, investigation: null, evidence: [], history: [], notes: [], fix,
});
const world = (extra: Parameters<typeof serve>[0] = {}, role: Role = 'ADMIN') =>
  serve({
    'GET /auth/me': [200, me(role)] as Answer, 'GET /projects': [200, paged([project])], 'GET /projects/p1': [200, connected], 'GET /regression/recommendations': [200, found],
    'GET /test-runs': [200, { ...paged([run]), counts: {}, people: [] }], 'GET /test-runs/n2': [404, refusal('NOT_FOUND', 'Not found.')], ...extra,
  });
const sent = (calls: ReturnType<typeof serve>) => calls.filter((c) => c.method !== 'GET');

test('an empty workspace explains the first step and shows no numbers', async () => {
  world({ 'GET /dashboard/summary': [200, dashboard] });
  const { container } = show('/');
  expect(await screen.findByRole('link', { name: 'Register a project' })).toBeTruthy();
  expect(screen.queryByRole('list', { name: 'Key numbers' })).toBeNull();
  await clean(container);
  cleanup();
  world({ 'GET /dashboard/summary': [200, dashboard] }, 'VIEWER');
  show('/');
  expect(await screen.findByText(/Ask an administrator or QA lead/)).toBeTruthy();
  expect(screen.queryByRole('link', { name: 'New test run' })).toBeNull();
});

const full: Dashboard = {
  ...dashboard, projects: { ...dashboard.projects, total: 1, active: 1 }, requirements: { total: 4, withApprovedTest: 3 }, testCases: { total: 9, approved: 6, toReview: 2, draft: 1, rejected: 0 },
  runs: { counts: { ...dashboard.runs.counts, total: 5, passed: 2, failed: 2, error: 1 }, passRate: 50 }, results: { counts: { ...dashboard.results.counts, total: 8, passed: 5, failed: 2, timedOut: 1, passedOnRetry: 1 }, passRate: 62.5 },
  failures: { total: 4, categories: [{ category: 'APPLICATION_BUG', count: 3 }], notClassified: 1 }, confirmedCauses: [{ category: 'NETWORK_FAILURE', count: 1 }],
  flaky: { total: 1, tests: [{ testCaseId: 't2', displayKey: 'SHOP-TC-002', title: 'Test 2', resultId: 'x2', passes: 4, failures: 2, comparableRuns: 6, riskScore: 0.4 }] },
  bugs: { total: 3, open: 1, inProgress: 1, resolved: 1, closed: 0, fixNotVerified: 1 }, trend: dashboard.trend.map((d, n) => (n === 29 ? { ...d, passed: 5, failed: 3, error: 0 } : d)), recentRuns: [run],
  health: [{ project: shop, environment: { id: 'e1', name: 'QA', status: 'ACTIVE' }, approvedTests: 6, runs: 5, passed: 5, failed: 3, passRate: 62.5, lastRun: { id: 'n2', displayKey: 'SHOP-RUN-002', status: 'PASSED' } }],
};

test('the overview shows the numbers of the server, and a number leads to a list with the same filter', async () => {
  const calls = world({ 'GET /dashboard/summary': [200, full] });
  const { container } = show('/?projectId=p1');
  const tiles = await screen.findByRole('list', { name: 'Key numbers' });
  expect(within(tiles).getAllByRole('listitem').map((t) => t.querySelector('strong')!.textContent)).toEqual(['4', '6', '5', '62.5%', '1', '0']);
  expect(within(tiles).getByText('5 of 8, 1 only on a retry')).toBeTruthy();
  expect(within(tiles).getByRole('link', { name: 'Approved tests' }).getAttribute('href')).toBe('/test-cases?projectId=p1&status=APPROVED');
  expect(screen.getByRole('list', { name: 'Suggested causes' }).textContent).toBe('Application bug3Not classified1');
  expect(screen.getByRole('list', { name: 'Confirmed causes' }).textContent).toBe('Network failure1');
  expect(screen.getByText('4 passed and 2 failed in 6 comparable runs')).toBeTruthy();
  await clean(container);
  fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-12-01' } });
  await waitFor(() => expect(calls.some((c) => c.path === '/dashboard/summary?projectId=p1&from=2026-12-01')).toBe(true));
  expect(within(tiles).queryByRole('link', { name: 'Approved tests' })).toBeNull();
  expect(within(tiles).getByRole('link', { name: 'Test runs' }).getAttribute('href')).toBe('/executions?projectId=p1&from=2026-12-01');
});

test('every day of the chart can be read with the keyboard and in a table', async () => {
  world({ 'GET /dashboard/summary': [200, full] });
  show('/');
  (await screen.findByRole('group', { name: /Test results per day/ })).focus();
  await user.keyboard('{ArrowLeft}');
  expect(screen.getByText(/5 passed, 3 failed or timed out, 0 error/)).toBeTruthy();
  await user.keyboard('{ArrowLeft}');
  expect(screen.getByText(/0 passed, 0 failed or timed out, 0 error/)).toBeTruthy();
  await user.click(screen.getByText('Show as a table'));
  const rows = within(screen.getByRole('table', { name: 'Test results per day' })).getAllByRole('row');
  expect(rows.map((r) => [...r.querySelectorAll('td')].map((c) => c.textContent).join()).slice(1)).toEqual(['5,3,0']);
});

test('when the overview cannot be loaded the filters stay and it can be tried again', async () => {
  let broken = true;
  world({ 'GET /dashboard/summary': () => (broken ? [500, refusal('INTERNAL_ERROR', 'Something went wrong.')] : [200, full]) });
  show('/');
  expect((await screen.findByRole('alert')).textContent).toContain('Reference: c-1');
  expect(screen.getByLabelText('Project')).toBeTruthy();
  broken = false;
  await click('Try again');
  expect(await screen.findByRole('list', { name: 'Key numbers' })).toBeTruthy();
});

test('every recommended test says why, and one that cannot run here cannot be chosen', async () => {
  const calls = world({ 'POST /regression/runs': [202, { runId: 'n2', displayKey: 'SHOP-RUN-002', status: 'QUEUED' }] });
  const { container } = show('/regression?bugId=b1');
  const first = (await screen.findByRole('checkbox', { name: 'Choose SHOP-TC-001' })) as HTMLInputElement;
  expect(first.closest('li')!.textContent).toContain('It is the test linked to SHOP-BUG-001.');
  expect(first.closest('li')!.textContent).toContain('Last 3: 2 passed, 1 failed');
  expect(screen.getAllByRole('checkbox').map((c) => [(c as HTMLInputElement).checked, (c as HTMLInputElement).disabled])).toEqual([[true, false], [false, false], [false, true]]);
  expect(screen.getByText('Cannot run here: This test was written for Staging.')).toBeTruthy();
  expect(screen.getByText(/3 other approved tests have no stored link/)).toBeTruthy();
  await clean(container);
  await user.click(first);
  expect(screen.getByText(/this run cannot verify the fix/)).toBeTruthy();
  await click('Start regression run');
  expect(screen.getByText('Choose at least one test.')).toBeTruthy();
  await click('Choose all runnable');
  await click('Start regression run');
  await waitFor(() => expect(sent(calls)).toHaveLength(1));
  expect(sent(calls)[0]).toMatchObject({ path: '/regression/runs', body: { bugId: 'b1', environmentId: 'e1', testCaseVersionIds: ['v1', 'v2'], retryCount: 0, runNote: '' } });
  expect(sent(calls)[0]!.headers['Idempotency-Key']).toMatch(/^[0-9a-f]{32}$/);
});

test('the same regression request keeps its key when it is tried again', async () => {
  let n = 0;
  const calls = world({ 'POST /regression/runs': () => (n++ ? [409, refusal('CHECK_RUNNING', 'A run for this fix is already going on.')] : new TypeError('offline')) });
  show('/regression?bugId=b1');
  await click('Start regression run');
  await screen.findByText(/did not answer/);
  await click('Start regression run');
  await screen.findByText('A run for this fix is already going on.');
  expect(new Set(sent(calls).map((c) => c.headers['Idempotency-Key'])).size).toBe(1);
});

test('nothing can be started for an open bug, by a viewer or in an archived project', async () => {
  world({ 'GET /regression/recommendations': [200, { ...found, source: { ...found.source, status: 'OPEN' } }] });
  show('/regression?bugId=b1');
  expect(await screen.findByText(/as soon as the bug is marked as resolved/)).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Start regression run' })).toBeNull();
  cleanup();
  world({}, 'VIEWER');
  show('/regression?bugId=b1');
  expect(((await screen.findByRole('checkbox', { name: 'Choose SHOP-TC-001' })) as HTMLInputElement).disabled).toBe(true);
  expect(screen.queryByRole('button', { name: 'Start regression run' })).toBeNull();
  cleanup();
  world({ 'GET /projects/p1': [200, { ...connected, status: 'ARCHIVED' }] });
  show('/regression?bugId=b1');
  expect(await screen.findByText(/project is archived/)).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Start regression run' })).toBeNull();
});

test('without a source one is chosen from the stored records, and without links the page says so', async () => {
  const calls = world({
    'GET /bugs': [200, { ...paged([bug]), counts: {}, people: [] }], 'GET /requirements': [200, paged([requirement])],
    'GET /regression/recommendations': [200, { ...found, source: { type: 'REQUIREMENT', id: 'r1', displayKey: 'SHOP-REQ-001', title: 'Checkout discount', status: 'DRAFT' }, items: [] }],
  });
  const { container } = show('/regression');
  expect(await screen.findByRole('link', { name: 'SHOP-BUG-001', description: '' })).toBeTruthy();
  await clean(container);
  await user.selectOptions(screen.getByLabelText('Start from'), 'REQUIREMENT');
  await user.click(await screen.findByRole('link', { name: 'SHOP-REQ-001' }));
  expect(await screen.findByText(/No stored link leads from SHOP-REQ-001 to a test. The project has 3 approved tests/)).toBeTruthy();
  expect(calls.some((c) => c.path === '/regression/recommendations?requirementId=r1')).toBe(true);
});

test('only a person decides about a fix, and only a clean pass can verify it', async () => {
  const calls = world({ 'GET /bugs/b1': [200, detail({ state: 'DECISION_NEEDED', checks: [check] })], 'POST /bugs/b1/fix-verifications': [201, detail({ state: 'VERIFIED', checks: [] })] });
  const { container } = show('/bugs/b1');
  const fix = await screen.findByRole('region', { name: 'Fix' });
  expect(fix.textContent).toContain('The results alone do not close or reopen the bug.');
  const decision = within(fix).getByLabelText('Decision') as HTMLSelectElement;
  expect(decision.value).toBe('');
  expect(screen.getByText(/No regression run has verified this fix/)).toBeTruthy();
  await clean(container);
  await click('Save decision');
  expect(screen.getByText('Choose what the results mean.')).toBeTruthy();
  await user.selectOptions(decision, 'FAILED');
  await click('Save decision');
  expect(screen.getByText('This is required.')).toBeTruthy();
  await user.selectOptions(decision, 'VERIFIED');
  await click('Save decision');
  await waitFor(() => expect(sent(calls)).toHaveLength(1));
  expect(sent(calls)[0]!.body).toEqual({ version: 7, runId: 'n2', outcome: 'VERIFIED', note: null });
});

test('a run that proves nothing cannot verify a fix, and its findings are named', async () => {
  world({ 'GET /bugs/b1': [200, detail({ state: 'DECISION_NEEDED', checks: [{ ...check, evidence: 'INCONCLUSIVE', findings: ['LINKED_TEST_MISSING', 'SAME_BUILD'] }] })] });
  show('/bugs/b1');
  const decision = await screen.findByLabelText('Decision');
  expect([...decision.querySelectorAll('option')].map((o) => o.value)).toEqual(['', 'FAILED', 'UNRESOLVED']);
  expect(screen.getByText('The test that is linked to this bug did not take part.')).toBeTruthy();
  expect(screen.getByText(/reports the same build/)).toBeTruthy();
  cleanup();
  world({ 'GET /bugs/b1': [200, detail({ state: 'VERIFIED', checks: [{ ...check, decision: { outcome: 'VERIFIED', note: null, by: 'Dev Two', at } }] }, { fixDecision: 'VERIFIED' })] }, 'VIEWER');
  show('/bugs/b1');
  expect(await screen.findByText('Dev Two', { exact: false })).toBeTruthy();
  expect(screen.queryByLabelText('Decision')).toBeNull();
});
