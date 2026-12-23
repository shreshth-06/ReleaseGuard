import { cleanup, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { afterEach, beforeAll, expect, test, vi } from 'vitest';
import type { Coverage, DiscoveredElement, Discovery, GenerationJob, Role, TestCase, TestCaseRow, TestCaseVersion } from './api';
import { coverage, me, paged, project, refusal, requirement, serve, show, type Answer } from './testing';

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

const ready = { ...requirement, status: 'READY_FOR_GENERATION' as const };
const discovery: Discovery = {
  summary: { id: 'd1', status: 'SUCCEEDED', diagnosticCode: null, buildLabel: null, requestedBy: 'Test Lead', createdAt: '2026-12-20T20:00:00Z', completedAt: '2026-12-20T20:01:00Z', pageCount: 1, finishedPages: 1, elementCount: 1 },
  outdated: true,
  pages: [{ part: 1, route: '/login', stateKey: 'anonymous', status: 'SUCCEEDED', errorCode: null, elementCount: 1 }],
};
const element: DiscoveredElement = { id: 'x1', elementKey: 'EL-1000', route: '/login', stateKey: 'anonymous', role: 'button', accessibleName: 'Sign in', testId: null, text: null, locator: { strategy: 'ROLE', role: 'button', value: 'Sign in' }, matchCount: 1, verification: 'VERIFIED' };
const row: TestCaseRow = {
  id: 't1', displayKey: 'SHOP-TC-001', title: 'Coupon applies once', project: ready.project, requirement: { id: 'r1', displayKey: 'SHOP-REQ-001', title: 'Checkout discount', revision: 1, currentRevision: 1 },
  testType: 'FUNCTIONAL', priority: 'HIGH', status: 'NEEDS_REVIEW', versionNumber: 1, versionId: 'v1', source: 'AI', simulated: true, updatedAt: '2026-12-20T20:00:00Z', version: 5,
};
const version: TestCaseVersion = {
  id: 'v1', versionNumber: 1, requirementRevision: 1, environmentId: 'e1', status: 'NEEDS_REVIEW', questions: [], contentHash: 'sha256:0', createdBy: 'Test Lead', createdAt: '2026-12-20T20:00:00Z', reviewedBy: null, reviewedAt: null, reason: null,
  plan: {
    title: row.title, objective: 'Check the coupon.', testType: 'FUNCTIONAL', priority: 'HIGH', criterionIds: ['AC-01'], preconditions: [],
    steps: [{ stepKey: 'S1', action: 'NAVIGATE', relativePath: '/login', timeoutSeconds: 15 }, { stepKey: 'S2', action: 'FILL', valueRef: 'QA_PASSWORD', timeoutSeconds: 20, locator: { strategy: 'LABEL', value: 'Password' }, source: { snapshotId: 'd0', elementKey: 'EL-0007' } }],
    expectedAssertions: [{ stepKey: 'A1', action: 'ASSERT_TEXT', expectedText: '$90.00', matchMode: 'EXACT', criterionId: 'AC-01', timeoutSeconds: 15, locator: { strategy: 'ROLE', role: 'status', value: 'Total' }, source: { snapshotId: 'd0', elementKey: 'EL-0009' } }],
  },
};
const good: TestCase = { summary: row, current: version, problems: [], criteria: requirement.acceptanceCriteria };
const open: TestCase = {
  ...good,
  summary: { ...row, status: 'NEEDS_INPUT' },
  current: { ...version, status: 'NEEDS_INPUT', questions: ['Which message?'], plan: { ...version.plan, steps: [version.plan.steps[0]!, { stepKey: 'S2', action: 'CLICK', unresolved: 'No button was found.', timeoutSeconds: 15 }] } },
  problems: [{ at: 'steps[1].locator', code: 'LOCATOR_NOT_VERIFIED', message: 'No button was found.' }],
};
const job: GenerationJob = {
  id: 'g1', requirementId: 'r1', requirementKey: 'SHOP-REQ-001', requirementRevision: 1, snapshotId: 'd1', status: 'RUNNING', provider: 'fake', model: 'simulated', simulated: true, focus: ['FUNCTIONAL'], scenarioCount: '3_TO_5',
  requestedBy: 'Test Lead', errorCode: null, testCases: [], refused: [], calls: 0, inputTokens: null, outputTokens: null, estimatedCostUsd: null, createdAt: '2026-12-20T20:00:00Z', completedAt: null,
};
const world = (role: Role = 'ADMIN', extra: Parameters<typeof serve>[0] = {}) =>
  serve({
    'GET /auth/me': [200, me(role)] as Answer, 'GET /projects': [200, paged([project])], 'GET /projects/p1': [200, project], 'GET /requirements': [200, paged([])], 'GET /requirements/r1': [200, ready], 'GET /requirements/r1/versions': [200, paged([ready])],
    'GET /environments/e1/discoveries': [200, [discovery]], 'GET /discoveries/d1': [200, discovery], 'GET /discoveries/d1/elements': [200, paged([element])],
    'GET /test-cases': [200, paged([row])], 'GET /test-cases/t1': [200, good], 'GET /test-cases/t1/versions': [200, [version]], ...extra,
  });

test('generation says that it is simulated, sends the chosen discovery, and follows the job', async () => {
  let shown: Coverage = coverage;
  const calls = world('QA_ENGINEER', {
    'GET /requirements/r1/coverage': () => [200, shown],
    'POST /requirements/r1/generate-tests': () => ((shown = { ...coverage, generations: [job] }), [202, { generationJobId: 'g1', status: 'QUEUED', statusUrl: '' }]),
  });
  const { container } = show('/requirements/r1/generate');
  expect(await screen.findByText('Simulated mode.')).toBeTruthy();
  expect(await screen.findByText(/has changed since this discovery/)).toBeTruthy();
  await clean(container);
  await user.click(screen.getByRole('checkbox', { name: /Negative/ }));
  await user.selectOptions(screen.getByLabelText('How many'), '3_TO_5');
  await user.type(screen.getByLabelText(/Guidance/), 'Coupons only');
  await click('Generate tests');
  expect(await screen.findByText('Generating tests. This page updates by itself.')).toBeTruthy();
  expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ requirementVersion: 1, snapshotId: 'd1', focus: ['FUNCTIONAL'], scenarioCount: '3_TO_5', additionalGuidance: 'Coupons only' });
  shown = { ...coverage, tests: [row], generations: [{ ...job, status: 'SUCCEEDED', testCases: [{ id: 't1', displayKey: row.displayKey, title: row.title, status: 'NEEDS_REVIEW' }], refused: [{ title: 'Copy', reason: 'DUPLICATE' }] }] };
  expect(await screen.findByRole('link', { name: 'Coupon applies once' }, { timeout: 4000 })).toBeTruthy();
  expect(screen.getByText(/does the same as another test/)).toBeTruthy();
  expect(screen.getAllByText('Simulated result').length).toBe(2);
  expect(screen.getByText(/No AI was called and nothing was paid/)).toBeTruthy();
});

test('a real provider is named, with its cost, and never called simulated', async () => {
  world('ADMIN', {
    'GET /requirements/r1/coverage': [200, { ...coverage, generator: { provider: 'openai', model: 'some-model', simulated: false }, generations: [{ ...job, provider: 'openai', model: 'some-model', simulated: false, status: 'FAILED', errorCode: 'AI_TIMEOUT', calls: 2, inputTokens: 10, outputTokens: 5, estimatedCostUsd: 0.0004 }] }],
  });
  show('/requirements/r1/generate');
  expect(await screen.findByText(/goes to openai \(some-model\) and can cost money/)).toBeTruthy();
  expect(screen.queryByText(/simulate:/)).toBeNull();
  cleanup();
  show('/requirements/r1');
  expect(await screen.findByText(/took too long/)).toBeTruthy();
  expect(screen.getByText(/2 calls, 10 input and 5 output tokens, estimated cost \$0.0004/)).toBeTruthy();
  expect(screen.queryByText('Simulated result')).toBeNull();
});

test('unclear wording is named before anything is generated', async () => {
  const hints = [{ at: 'AC-01', code: 'VAGUE', message: '“quickly” can mean different things.', blocking: false }];
  world('ADMIN', { 'GET /requirements/r1/coverage': [200, { ...coverage, hints }] });
  const { container } = show('/requirements/r1/generate');
  expect(await screen.findByText(/AC-01: “quickly” can mean/)).toBeTruthy();
  expect(screen.getByText(/This is advice/)).toBeTruthy();
  await clean(container);
  cleanup();
  world('VIEWER', { 'GET /requirements/r1/coverage': [200, { ...coverage, hints: [{ ...hints[0], blocking: true }] }] });
  show('/requirements/r1');
  expect(await screen.findByText(/cannot be generated until/)).toBeTruthy();
});

test('generation needs a discovery and a kind of test, and a refusal is shown', async () => {
  const calls = world('ADMIN', { 'GET /environments/e1/discoveries': [200, []] });
  show('/requirements/r1/generate');
  expect(await screen.findByText(/have not been discovered yet/)).toBeTruthy();
  await user.click(screen.getByRole('checkbox', { name: /Functional/ }));
  await user.click(screen.getByRole('checkbox', { name: /Negative/ }));
  await click('Generate tests');
  expect(screen.getByText('Discover the pages of this environment first.')).toBeTruthy();
  expect(screen.getByText('Choose at least one.')).toBeTruthy();
  expect(calls.some((c) => c.method === 'POST')).toBe(false);
  cleanup();
  world('ADMIN', { 'POST /requirements/r1/generate-tests': [429, refusal('GENERATION_LIMIT', 'You can ask for 10 generations per hour.')] });
  show('/requirements/r1/generate');
  await screen.findByText(/1 elements/);
  await click('Generate tests');
  expect(await screen.findByText('You can ask for 10 generations per hour.')).toBeTruthy();
});

test.each(['DEVELOPER', 'VIEWER'] as Role[])('%s can read tests but not decide', async (role) => {
  world(role);
  show('/requirements/r1/generate');
  expect(await screen.findByText('You do not have access to this')).toBeTruthy();
  cleanup();
  show('/test-cases/t1');
  expect(await screen.findByRole('heading', { level: 1, name: 'Coupon applies once' })).toBeTruthy();
  for (const name of ['Approve', 'Reject', 'Archive']) expect(screen.queryByRole('button', { name })).toBeNull();
  expect(screen.queryByRole('link', { name: 'Edit' })).toBeNull();
  cleanup();
  show('/test-cases');
  expect(await screen.findByRole('link', { name: 'Coupon applies once' })).toBeTruthy();
  expect(screen.queryByRole('checkbox')).toBeNull();
});

test('the list selects only tests that wait for review and approves them together', async () => {
  const calls = world('QA_LEAD', { 'GET /test-cases': [200, paged([row, { ...row, id: 't2', displayKey: 'SHOP-TC-002', title: 'Other', status: 'NEEDS_INPUT' }])], 'POST /test-cases/bulk-approve': [200, { approved: 1 }] });
  const { container } = show('/test-cases?status=NEEDS_REVIEW');
  await user.click(await screen.findByRole('checkbox', { name: 'Select SHOP-TC-001' }));
  expect(screen.queryByRole('checkbox', { name: 'Select SHOP-TC-002' })).toBeNull();
  await clean(container);
  await click('Approve 1 selected');
  expect(calls.some((c) => c.method === 'POST')).toBe(false);
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Approve 1 selected' }));
  await waitFor(() => expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ items: [{ testCaseId: 't1', versionId: 'v1', version: 5 }] }));
  expect(calls.some((c) => c.path.includes('status=NEEDS_REVIEW'))).toBe(true);
});

test('a complete test shows its steps, and approval asks first', async () => {
  let current = good;
  const calls = world('QA_ENGINEER', { 'GET /test-cases/t1': () => [200, current], 'POST /test-cases/t1/versions/v1/approve': () => ((current = { ...good, summary: { ...row, status: 'APPROVED' }, current: { ...version, status: 'APPROVED' } }), [200, current]) });
  const { container } = show('/test-cases/t1');
  expect((await screen.findAllByText(/with the value of QA_PASSWORD/)).length).toBeGreaterThan(0);
  expect(screen.getAllByText(/exactly “\$90.00”/).length).toBeGreaterThan(0);
  expect(screen.getByText('Simulated result')).toBeTruthy();
  await clean(container);
  await click('Approve');
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Approve' }));
  await waitFor(() => expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull());
  expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ version: 5 });
  expect(screen.queryByRole('button', { name: 'Reject' })).toBeNull();
});

test('an unfinished test cannot be approved and says why; rejecting needs a reason', async () => {
  const calls = world('QA_LEAD', { 'GET /test-cases/t1': [200, open], 'POST /test-cases/t1/versions/v1/reject': [200, good] });
  show('/test-cases/t1');
  expect(await screen.findByText('This test cannot be approved yet.')).toBeTruthy();
  expect(screen.getByText('Step 2: No button was found.')).toBeTruthy();
  expect(screen.getByText('Question: Which message?')).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
  await user.click(screen.getByText('Reject this version'));
  await user.type(screen.getByLabelText('Reason'), 'no');
  await click('Reject');
  expect(screen.getByText('Use at least 10 characters.')).toBeTruthy();
  await user.type(screen.getByLabelText('Reason'), ', this proves nothing');
  await click('Reject');
  await waitFor(() => expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ version: 5, reason: 'no, this proves nothing' }));
});

test('editing settles a missing element and a question, and sends element IDs only', async () => {
  const calls = world('QA_ENGINEER', { 'GET /test-cases/t1': [200, open], 'PATCH /test-cases/t1/draft': [200, good] });
  const { container } = show('/test-cases/t1/edit');
  expect(await screen.findByText('Choose an element: No button was found.')).toBeTruthy();
  await clean(container);
  const step = within(screen.getByRole('group', { name: 'Step 2' }));
  await user.selectOptions(step.getByLabelText('Page'), '1');
  await user.selectOptions(step.getByLabelText('Element'), await step.findByRole('option', { name: 'button Sign in' }));
  await click('Settled: Which message?');
  await click('Save for review');
  await waitFor(() => expect(calls.some((c) => c.method === 'PATCH')).toBe(true));
  const body = calls.find((c) => c.method === 'PATCH')!.body;
  expect(body.steps[1]).toEqual({ action: 'CLICK', timeoutSeconds: 15, snapshotId: 'd1', elementRef: 'EL-1000' });
  expect(body.expectedAssertions[0]).toEqual({ action: 'ASSERT_TEXT', timeoutSeconds: 15, criterionId: 'AC-01', snapshotId: 'd0', elementRef: 'EL-0009', expectedText: '$90.00', matchMode: 'EXACT' });
  expect(body).toMatchObject({ questions: [], submit: true, version: 5 });
  expect(JSON.stringify(body)).not.toContain('locator');
});

test('a new test is checked before sending, and server errors stand at their step', async () => {
  const calls = world('ADMIN', { 'POST /test-cases': [400, refusal('VALIDATION_FAILED', 'Check the marked fields.', [{ field: 'steps[0]', code: 'ROUTE_NOT_ALLOWED', message: 'Give a path under the allowed routes.' }])] });
  show('/test-cases/new?projectId=p1&requirementId=r1');
  await click('Save draft');
  expect(screen.getAllByText('This is required.').length).toBe(2);
  expect(screen.getByText('Choose at least one, or make the test exploratory.')).toBeTruthy();
  expect(calls.some((c) => c.method === 'POST')).toBe(false);
  await user.type(screen.getByLabelText('Title'), 'Open the page');
  await user.type(screen.getByLabelText('Objective'), 'Check that it opens.');
  await user.click(screen.getByRole('checkbox', { name: /AC-01/ }));
  await user.type(screen.getByLabelText('Path'), '/admin');
  await click('Save draft');
  const step = within(screen.getByRole('group', { name: 'Step 1' }));
  expect(await step.findByText('Give a path under the allowed routes.')).toBeTruthy();
  expect(step.getByLabelText('Action').getAttribute('aria-invalid')).toBe('true');
  expect(calls.find((c) => c.method === 'POST')!.body).toMatchObject({ projectId: 'p1', environmentId: 'e1', requirementId: 'r1', submit: false, expectedAssertions: [{ action: 'ASSERT_VISIBLE' }] });
});

test('a test of an older requirement revision says so', async () => {
  world('ADMIN', { 'GET /test-cases/t1': [200, { ...good, summary: { ...row, requirement: { ...row.requirement!, currentRevision: 2 } } }] });
  show('/test-cases/t1');
  expect(await screen.findByText(/has a newer revision \(2\)/)).toBeTruthy();
});
