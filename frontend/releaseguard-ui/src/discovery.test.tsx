import { cleanup, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { afterEach, beforeAll, expect, test, vi } from 'vitest';
import type { DiscoveredElement, Discovery, Environment, Journey, Role, WorkerTask } from './api';
import { environment, me, paged, project, refusal, serve, show, type Answer } from './testing';
import { nameOf } from './pages/Journey';
import { explain } from './worker';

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

const task: WorkerTask = { id: 't1', status: 'SUCCEEDED', diagnosticCode: null, buildLabel: '1.0.0+none', environmentVersion: 1, createdAt: '2026-12-20T20:00:00Z', completedAt: '2026-12-20T20:00:02Z' };
const discovery: Discovery = {
  summary: { id: 'd1', status: 'PARTIAL', diagnosticCode: null, buildLabel: '1.0.0+none', requestedBy: 'Test Lead', createdAt: '2026-12-20T20:00:00Z', completedAt: '2026-12-20T20:01:00Z', pageCount: 2, finishedPages: 2, elementCount: 2 },
  outdated: false,
  pages: [
    { part: 1, route: '/login', stateKey: 'anonymous', status: 'SUCCEEDED', errorCode: null, elementCount: 2 },
    { part: 2, route: '/cart', stateKey: 'anonymous', status: 'FAILED', errorCode: 'HTTP_500', elementCount: 0 },
  ],
};
const element: DiscoveredElement = { id: 'x1', elementKey: 'EL-1000', route: '/login', stateKey: 'anonymous', role: 'button', accessibleName: 'Sign in', testId: null, text: 'Sign in', locator: { strategy: 'ROLE', role: 'button', value: 'Sign in' }, matchCount: 1, verification: 'VERIFIED' };
const several: DiscoveredElement = { ...element, id: 'x2', elementKey: 'EL-1001', accessibleName: 'Add', locator: { strategy: 'ROLE', role: 'button', value: 'Add' }, matchCount: 2, verification: 'AMBIGUOUS' };
const journey: Journey = {
  id: 'j1', stateKey: 'signed-in', status: 'DRAFT', approvedBy: null, approvedAt: null, version: 3,
  steps: [{ stepKey: 'S1', action: 'NAVIGATE', relativePath: '/login' }, { stepKey: 'S2', action: 'CLICK', locator: { strategy: 'ROLE', role: 'button', value: 'Sign in' }, source: { snapshotId: 'd1', elementKey: 'EL-1000' } }],
};
const MAP = '/projects/p1/environments/e1/map';
const world = (role: Role = 'ADMIN', env: Partial<Environment> = {}, extra: Parameters<typeof serve>[0] = {}) =>
  serve({
    'GET /auth/me': [200, me(role)] as Answer,
    'GET /projects/p1': [200, { ...project, environments: [{ ...environment, ...env }] }],
    'GET /environments/e1/discoveries': [200, [{ ...discovery, pages: [] }]],
    'GET /discoveries/d1': [200, discovery],
    'GET /discoveries/d1/elements': [200, paged([element, several])],
    'GET /environments/e1/journeys': [200, [journey]],
    'GET /requirements': [200, paged([])],
    ...extra,
  });

test('the map shows pages, problems in words, and how each element is found', async () => {
  const calls = world();
  const { container } = show(MAP);
  expect(await screen.findByText(/2 matches/)).toBeTruthy();
  expect(screen.getByText('The application answered with error 500.')).toBeTruthy();
  expect(screen.getAllByText('Role: button “Sign in”', { exact: false }).length).toBeGreaterThan(0);
  await user.selectOptions(screen.getByLabelText('Page'), '1');
  await waitFor(() => expect(calls.some((c) => c.path.includes('route=%2Flogin') && c.path.includes('stateKey=anonymous'))).toBe(true));
  expect((await axe.run(container, { rules: { 'color-contrast': { enabled: false } } })).violations).toEqual([]);
});

test('an outdated map and a new build are pointed out', async () => {
  world('ADMIN', { lastCheck: { ...task, buildLabel: '1.0.1+none' } }, { 'GET /discoveries/d1': [200, { ...discovery, outdated: true }] });
  show(MAP);
  expect(await screen.findByText(/environment has changed since this discovery/)).toBeTruthy();
  expect(screen.getByText(/new build since this discovery/)).toBeTruthy();
});

test('discovery starts once, and a refusal is shown', async () => {
  const calls = world('QA_ENGINEER', {}, { 'POST /environments/e1/discoveries': [409, refusal('ALREADY_RUNNING', 'This is already running.')] });
  show(MAP);
  await click('Discover again');
  expect((await screen.findByRole('alert')).textContent).toContain('This is already running.');
  expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
  expect(screen.queryByRole('button', { name: 'Check connection' })).toBeNull();
});

test('a running discovery shows progress and cannot be started again', async () => {
  const running = { ...discovery, summary: { ...discovery.summary, status: 'PENDING' as const, finishedPages: 1 }, pages: [] };
  const calls = world('ADMIN', {}, { 'GET /environments/e1/discoveries': [200, [running]], 'GET /environments/e1/journeys': [200, []] });
  show(MAP);
  expect(await screen.findByText('Running: 1 of 2 pages read')).toBeTruthy();
  await click('Discover again');
  expect(calls.some((c) => c.method === 'POST')).toBe(false);
});

test.each<Role>(['VIEWER', 'DEVELOPER'])('%s can read the map but change nothing', async (role) => {
  world(role);
  show(MAP);
  await screen.findByText(/2 matches/);
  for (const name of ['Discover again', 'Check connection', 'Approve', 'Delete']) expect(screen.queryByRole('button', { name })).toBeNull();
  expect(screen.queryByRole('link', { name: /journey/ })).toBeNull();
});

test('the connection check runs from the project page and explains a failure', async () => {
  let env = { ...environment };
  const calls = world('QA_LEAD', {}, {
    'GET /projects/p1': () => [200, { ...project, environments: [env] }],
    'POST /environments/e1/connection-check': () => ((env = { ...env, status: 'CONNECTION_ERROR', lastCheck: { ...task, status: 'FAILED', diagnosticCode: 'CONNECTION_FAILED' } }), [202, task]),
  });
  show('/projects/p1');
  await click('Check connection');
  expect(await screen.findByText(/did not accept a connection/)).toBeTruthy();
  expect(screen.getByText('Connection error')).toBeTruthy();
  expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
});

test('approval shows the steps and sends the version that was read', async () => {
  const calls = world('ADMIN', {}, { 'POST /journeys/j1/approve': [200, { ...journey, status: 'APPROVED' }] });
  show(MAP);
  await click('Approve');
  const dialog = await screen.findByRole('dialog');
  expect(within(dialog).getByText(/Click Role: button “Sign in”/)).toBeTruthy();
  await user.click(within(dialog).getByRole('button', { name: 'Approve' }));
  await waitFor(() => expect(calls.find((c) => c.path === '/journeys/j1/approve')?.body).toEqual({ version: 3 }));
});

test('a journey is built from discovered elements only', async () => {
  const calls = world('QA_ENGINEER', {}, {
    'GET /discoveries/d1/elements': [200, paged([element, { ...element, id: 'x3', elementKey: 'EL-1002', role: 'textbox', accessibleName: 'Password' }])],
    'POST /environments/e1/journeys': [201, journey],
  });
  show('/projects/p1/environments/e1/journeys/new');
  await user.click(await screen.findByRole('button', { name: 'Save draft' }));
  expect(await screen.findByText(/Use 2 to 40 small letters/)).toBeTruthy();
  expect(screen.getByText('Give a path such as /login.')).toBeTruthy();
  await user.type(screen.getByLabelText(/Name of the state/), 'signed-in');
  await user.type(screen.getByLabelText('Path'), '/login');
  await user.click(screen.getByRole('button', { name: 'Add step' }));
  const step = screen.getByRole('group', { name: 'Step 2' });
  await user.selectOptions(within(step).getByLabelText('Action'), 'FILL');
  await user.selectOptions(within(step).getByLabelText('Page'), '1');
  await within(step).findByRole('option', { name: 'textbox Password' });
  await user.selectOptions(within(step).getByLabelText('Element'), 'EL-1002');
  await user.selectOptions(within(step).getByLabelText('Value'), 'QA_PASSWORD');
  expect(within(step).queryByLabelText('Text to type')).toBeNull();
  await user.click(screen.getByRole('button', { name: 'Save draft' }));
  await waitFor(() => expect(calls.find((c) => c.method === 'POST')?.body).toEqual({
    stateKey: 'signed-in',
    steps: [{ action: 'NAVIGATE', relativePath: '/login' }, { action: 'FILL', element: { snapshotId: 'd1', elementKey: 'EL-1002' }, valueRef: 'QA_PASSWORD' }],
  }));
  expect(calls.find((c) => c.path.includes('/elements'))!.path).toContain('verification=VERIFIED');
});

test('a refused step is shown at that step', async () => {
  world('ADMIN', {}, { 'PATCH /journeys/j1': [400, refusal('VALIDATION_FAILED', 'Check the highlighted fields.', [{ field: 'steps[1]', code: 'STEP_INVALID', message: 'Step 2: Choose another element.' }])] });
  show('/projects/p1/environments/e1/journeys/j1');
  await user.click(await screen.findByRole('button', { name: 'Save draft' }));
  const step = await screen.findByRole('group', { name: 'Step 2' });
  expect(await within(step).findByText('Step 2: Choose another element.')).toBeTruthy();
  expect(document.activeElement).toBe(within(step).getByLabelText('Action'));
});

test('codes become sentences, and unknown ones stay visible', () => {
  expect(explain('STEP_S3_NOT_FOUND')).toBe('Step 3: the element was not found.');
  expect(explain('STEP_S4_HTTP_500')).toBe('Step 4: The application answered with error 500.');
  expect(explain('SOMETHING_NEW')).toBe('Problem code SOMETHING_NEW.');
});

test('two elements that read the same can be told apart', () => {
  const price = (testId: string): DiscoveredElement => ({ ...element, role: null, accessibleName: null, testId, text: '$100.00', locator: { strategy: 'TEST_ID', value: testId } });
  expect([nameOf(price('subtotal')), nameOf(price('total'))]).toEqual(['$100.00 (test ID subtotal)', '$100.00 (test ID total)']);
  expect(nameOf(element)).toBe('button Sign in');
  expect(nameOf({ ...element, role: null, accessibleName: null, text: null, testId: 'logo', locator: { strategy: 'TEST_ID', value: 'logo' } })).toBe('logo');
});
