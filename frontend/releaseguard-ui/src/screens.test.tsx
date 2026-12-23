import { cleanup, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { afterEach, beforeAll, expect, test, vi } from 'vitest';
import type { Member, Role } from './api';
import { environment, me, paged, project, refusal, requirement, serve, show, type Answer } from './testing';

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
  document.cookie = 'XSRF-TOKEN=; Max-Age=0';
});

const user = userEvent.setup();
const click = async (name: string | RegExp, role = 'button') => user.click(await screen.findByRole(role, { name }));
const box = (name: string | RegExp) => screen.findByLabelText(name) as Promise<HTMLInputElement>;
const fill = async (name: string | RegExp, text: string) => {
  const field = await box(name);
  await user.clear(field);
  if (text) await user.type(field, text);
};
const heading = async (name: string) => expect(await screen.findByRole('heading', { level: 1, name })).toBeTruthy();

const signedIn = (role: Role = 'ADMIN') => ({ 'GET /auth/me': [200, me(role)] as Answer });
const member: Member = { id: 'm1', userId: 'u1', displayName: 'Test Lead', email: 'lead@releaseguard.example', role: 'ADMIN', status: 'ACTIVE', passwordPending: false, lastLoginAt: null, temporaryPassword: null };
const other: Member = { ...member, id: 'm2', userId: 'u2', displayName: 'Other Person', email: 'other@releaseguard.example', role: 'VIEWER' };
const members = { 'GET /workspaces/w1/members': [200, [member, other]] as Answer };

test('signing in checks the fields, sends the CSRF token and opens the requested page', async () => {
  document.cookie = 'XSRF-TOKEN=token-1';
  const calls = serve({ 'GET /auth/me': [401, refusal('UNAUTHORIZED', 'Sign in')], 'POST /auth/login': [200, me()], 'GET /projects': [200, paged([project])] });
  show('/projects');
  await click('Sign in');
  expect(screen.getAllByText('This is required.')).toHaveLength(2);
  expect(document.activeElement).toBe(await box('Email'));
  expect(calls.some((c) => c.method === 'POST')).toBe(false);
  await fill('Email', 'lead@releaseguard.example');
  await fill('Password', ' spaces stay ');
  await click('Sign in');
  expect(await screen.findByRole('link', { name: 'BuggyShop' })).toBeTruthy();
  const login = calls.find((c) => c.method === 'POST')!;
  expect(login.body.password).toBe(' spaces stay ');
  expect(login.headers['X-XSRF-TOKEN']).toBe('token-1');
  expect(localStorage.length + sessionStorage.length).toBe(0);
});

test('a wrong password shows the general message', async () => {
  serve({ 'GET /auth/me': [401], 'POST /auth/login': [401, refusal('INVALID_CREDENTIALS', 'Incorrect email or password.')] });
  show();
  await fill('Email', 'a@b.example');
  await fill('Password', 'wrong');
  await click('Sign in');
  expect((await screen.findByRole('alert')).textContent).toContain('Incorrect email or password.');
  expect(screen.queryByText(/session ended/i)).toBeNull();
});

test('a temporary password must be replaced before anything else opens', async () => {
  const calls = serve({ 'GET /auth/me': [200, me('VIEWER', { mustChangePassword: true, workspace: null, workspaces: [] })], 'POST /auth/password': [200, me('VIEWER')], 'GET /projects': [200, paged([])] });
  show('/projects');
  await heading('Choose your own password');
  expect(screen.queryByRole('navigation')).toBeNull();
  await fill('Temporary password', 'temporary');
  await fill('New password', 'a-new-password-1');
  await fill('New password again', 'different');
  await click('Save password');
  expect(screen.getByText('The two new passwords differ.')).toBeTruthy();
  await fill('New password again', 'a-new-password-1');
  await click('Save password');
  await heading('Projects');
  expect(calls.find((c) => c.method === 'POST')!.body).toEqual({ currentPassword: 'temporary', newPassword: 'a-new-password-1' });
});

test('an ended session returns to sign-in', async () => {
  let live = true;
  serve({ 'GET /auth/me': () => (live ? [200, me()] : [401]), 'GET /projects': () => ((live = false), [401, refusal('UNAUTHORIZED', 'Sign in')]) });
  show('/projects');
  expect(await screen.findByText(/Your session ended/)).toBeTruthy();
});

test('signing out forgets everything that was loaded', async () => {
  serve({ ...signedIn(), 'GET /projects': [200, paged([project])], 'POST /auth/logout': [204] });
  show('/projects');
  await screen.findByRole('link', { name: 'BuggyShop' });
  await click('Sign out');
  await heading('Sign in to ReleaseGuard');
  expect(screen.queryByText('BuggyShop')).toBeNull();
  expect(screen.queryByText(/Your session ended/)).toBeNull();
});

test('an expired CSRF token is renewed once and the change is sent again', async () => {
  document.cookie = 'XSRF-TOKEN=old';
  let tries = 0;
  const calls = serve({
    'GET /auth/me': () => ((document.cookie = tries ? 'XSRF-TOKEN=new' : 'XSRF-TOKEN=old'), [200, me()]),
    'GET /requirements/r1': [200, requirement],
    'GET /requirements/r1/versions': [200, paged([requirement])],
    'POST /requirements/r1/mark-ready': () => (++tries === 1 ? [403, refusal('CSRF_TOKEN_INVALID', 'Reload')] : [200, requirement]),
  });
  show('/requirements/r1');
  await click('Mark ready');
  await waitFor(() => expect(tries).toBe(2));
  expect(calls.filter((c) => c.method === 'POST').map((c) => c.headers['X-XSRF-TOKEN'])).toEqual(['old', 'new']);
});

test('switching workspace replaces the session', async () => {
  const two = { workspaces: [{ id: 'w1', name: 'Demo team', role: 'ADMIN' as const }, { id: 'w2', name: 'Other team', role: 'VIEWER' as const }] };
  const calls = serve({ 'GET /auth/me': [200, me('ADMIN', two)], 'GET /projects': [200, paged([project])], 'POST /auth/workspace': [200, me('VIEWER', { ...two, workspace: { ...me().workspace!, id: 'w2', name: 'Other team' } })] });
  show('/projects');
  await user.selectOptions(await screen.findByRole('combobox', { name: 'Workspace' }), 'w2');
  await waitFor(() => expect(screen.queryByRole('link', { name: 'New project' })).toBeNull());
  expect(calls.filter((c) => c.path.startsWith('/projects'))).toHaveLength(2);
});

test('project list: loading, results, filters in the request, and pages', async () => {
  const calls = serve({ ...signedIn(), 'GET /projects': [200, paged([project], { totalItems: 30, totalPages: 2 })] });
  show('/projects?status=ACTIVE');
  expect(await screen.findByRole('link', { name: 'BuggyShop' })).toBeTruthy();
  await user.type(screen.getByRole('searchbox'), 'shop & co{Enter}');
  await waitFor(() => expect(calls.at(-1)!.path).toBe('/projects?q=shop+%26+co&status=ACTIVE'));
  await click('Next');
  await waitFor(() => expect(calls.at(-1)!.path).toContain('page=1'));
  await user.selectOptions(await box('Environment'), 'QA');
  await waitFor(() => expect(calls.at(-1)!.path).toBe('/projects?q=shop+%26+co&status=ACTIVE&environment=QA'));
});

test('lists explain empty, filtered and failed states', async () => {
  let answer: Answer = [200, paged([])];
  serve({ ...signedIn('VIEWER'), 'GET /projects': () => answer });
  show('/projects');
  expect(await screen.findByText('No projects yet')).toBeTruthy();
  expect(screen.queryByRole('link', { name: 'New project' })).toBeNull();
  cleanup();
  show('/projects?q=zzz');
  expect(await screen.findByText('No matching projects')).toBeTruthy();
  cleanup();
  answer = [500, refusal('INTERNAL_ERROR', 'Something went wrong.')];
  show('/projects');
  expect((await screen.findByRole('alert')).textContent).toContain('Reference: c-1');
  answer = [200, paged([project])];
  await click('Try again');
  expect(await screen.findByRole('link', { name: 'BuggyShop' })).toBeTruthy();
});

test('creating a project sends exactly what the API expects', async () => {
  const calls = serve({ ...signedIn('QA_LEAD'), ...members, 'POST /projects': [201, project], 'GET /projects/p1': [200, project], 'GET /requirements': [200, paged([])] });
  show('/projects/new');
  await fill('Project name', 'Buggy shop');
  expect((await box('Project key')).value).toBe('BUGGY-SHOP');
  await click('Save project');
  expect(screen.getByText('Add at least one route, such as /products.')).toBeTruthy();
  await fill('Base URL', 'http://buggyshop:3001');
  await fill('Allowed routes', '/login{Enter}/../x');
  await fill(/Test account references/, 'QA_PASSWORD=hunter2');
  await click('Save project');
  expect(screen.getByText(/Start with \/ and use letters/)).toBeTruthy();
  expect(screen.getByText(/Never enter the password itself/).textContent).not.toContain('hunter2');
  await fill('Allowed routes', '/login{Enter}/products');
  await fill(/Test account references/, 'QA_PASSWORD = env:RG_QA_PASSWORD');
  await click('Save project');
  await heading('BuggyShop');
  expect(calls.find((c) => c.method === 'POST')!.body).toEqual({
    name: 'Buggy shop', projectKey: 'BUGGY-SHOP', description: '', ownerUserId: 'u1',
    initialEnvironment: { name: 'QA', browser: 'CHROMIUM', baseUrl: 'http://buggyshop:3001', allowedRoutePrefixes: ['/login', '/products'], healthCheckPath: '', credentialRefs: { QA_PASSWORD: 'env:RG_QA_PASSWORD' } },
  });
});

test('server field errors appear at their fields and keep what was typed', async () => {
  serve({
    ...signedIn(), ...members, 'GET /projects/p1': [200, project],
    'PATCH /environments/e1': [400, refusal('VALIDATION_FAILED', 'Check the highlighted fields.', [
      { field: 'baseUrl', code: 'TARGET_NOT_ALLOWED', message: 'This address is not approved.' },
      { field: 'allowedRoutePrefixes[1]', code: 'PATH_INVALID', message: 'Bad route.' },
      { field: 'surprise', code: 'X', message: 'Unknown field problem.' }])],
  });
  show('/projects/p1/environments/e1');
  await fill('Base URL', 'http://postgres:5432');
  await click('Save environment');
  expect(await screen.findByText('This address is not approved.')).toBeTruthy();
  expect(screen.getByText('Bad route.')).toBeTruthy();
  expect(screen.getByText(/Unknown field problem/)).toBeTruthy();
  const url = await box('Base URL');
  expect(url.value).toBe('http://postgres:5432');
  expect(document.activeElement).toBe(url);
  expect(document.getElementById(url.getAttribute('aria-describedby')!.split(' ')[1]!)!.textContent).toBe('This address is not approved.');
});

test('a stale edit offers the latest version', async () => {
  let current = project;
  serve({ ...signedIn(), ...members, 'GET /projects/p1': () => [200, current], 'PATCH /projects/p1': [409, refusal('STALE_UPDATE', 'Someone changed this.')] });
  show('/projects/p1/edit');
  await fill('Project name', 'My name');
  await click('Save project');
  await screen.findByText('Someone changed this.');
  current = { ...project, name: 'Their name', version: 3 };
  await click(/Load the latest version/);
  await waitFor(async () => expect((await box('Project name')).value).toBe('Their name'));
});

test('archiving asks first; archived projects are read-only', async () => {
  let current = project;
  const calls = serve({
    ...signedIn(), 'GET /projects/p1': () => [200, current], 'GET /requirements': [200, paged([requirement])],
    'POST /projects/p1/archive': () => ((current = { ...project, status: 'ARCHIVED' }), [200, current]),
  });
  show('/projects/p1');
  await click('Archive');
  const dialog = screen.getByRole('dialog');
  expect(calls.some((c) => c.method === 'POST')).toBe(false);
  await user.click(within(dialog).getByRole('button', { name: 'Archive' }));
  expect(await screen.findByText('This project is archived and read-only.')).toBeTruthy();
  expect(screen.queryByRole('link', { name: /Edit/ })).toBeNull();
  expect(screen.getByRole('button', { name: 'Restore' })).toBeTruthy();
});

test('viewers see no addresses, references or actions', async () => {
  const calls = serve({ ...signedIn('VIEWER'), 'GET /projects/p1': [200, { ...project, environments: [{ ...environment, baseUrl: null, credentialRefs: null }] }], 'GET /requirements': [200, paged([])] });
  show('/projects/p1');
  expect(await screen.findByText('Hidden for viewers')).toBeTruthy();
  for (const name of [/Edit/, /Archive/, /Add environment/, /New requirement/]) {
    expect(screen.queryByRole('link', { name }) ?? screen.queryByRole('button', { name })).toBeNull();
  }
  expect(calls.some((c) => c.path.startsWith('/audit-events'))).toBe(false);
});

test.each(['/projects/new', '/projects/p1/edit', '/projects/p1/environments/new', '/requirements/new', '/requirements/r1/edit', '/settings/members', '/settings/audit'])(
  'a viewer opening %s directly gets a clear refusal', async (path) => {
    serve({ ...signedIn('VIEWER'), 'GET /projects/p1': [200, project], 'GET /requirements/r1': [200, requirement] });
    show(path);
    expect(await screen.findByText('You do not have access to this')).toBeTruthy();
  });

test('creating a requirement: one row per criterion, focus follows, ready flag', async () => {
  const calls = serve({ ...signedIn('QA_ENGINEER'), 'GET /projects': [200, paged([project])], 'POST /requirements': [201, requirement], 'GET /requirements/r1': [200, requirement], 'GET /requirements/r1/versions': [200, paged([requirement])] });
  show('/requirements/new?projectId=p1');
  await click('Save draft');
  expect(screen.getAllByText('This is required.')).toHaveLength(3);
  await waitFor(() => expect(document.activeElement?.getAttribute('name')).toBe('title'));
  await fill('Title', 'Checkout discount');
  await fill('User story or description', 'As a customer, I want my coupon to apply once.');
  await fill('New criterion 1', 'The discount applies once.');
  await click('Add criterion');
  expect(document.activeElement).toBe(await box('New criterion 2'));
  await user.keyboard('Second one here');
  await click('Add criterion');
  await click('Remove new criterion 3');
  expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Add criterion' }));
  await fill(/^Tags/, 'checkout, , cart');
  await click('Save and mark ready');
  await heading('Checkout discount');
  expect(calls.find((c) => c.method === 'POST')!.body).toEqual({
    projectId: 'p1', title: 'Checkout discount', description: 'As a customer, I want my coupon to apply once.', priority: 'MEDIUM', tags: ['checkout', 'cart'],
    sourceReference: '', acceptanceCriteria: [{ description: 'The discount applies once.' }, { description: 'Second one here' }], markReady: true,
  });
});

test('editing keeps criterion IDs and sends the opened version', async () => {
  const calls = serve({ ...signedIn('DEVELOPER'), 'GET /projects': [200, paged([project])], 'GET /requirements/r1': [200, { ...requirement, status: 'READY_FOR_GENERATION' }], 'PATCH /requirements/r1': [200, requirement], 'GET /requirements/r1/versions': [200, paged([requirement])] });
  show('/requirements/r1/edit');
  expect(await screen.findByText(/returns this requirement to Draft/)).toBeTruthy();
  await click('Remove AC-01');
  await click('Add criterion');
  await user.keyboard('A new outcome');
  await click('Save draft');
  await heading('Checkout discount');
  const { body } = calls.find((c) => c.method === 'PATCH')!;
  expect(body.version).toBe(4);
  expect(body.markReady).toBe(false);
  expect(body.acceptanceCriteria).toEqual([{ key: 'AC-02', description: 'A bad coupon shows an error.' }, { description: 'A new outcome' }]);
});

test('requirement detail: actions fit the status, dates use the workspace time zone', async () => {
  let current = requirement;
  serve({
    ...signedIn(), 'GET /requirements/r1': () => [200, current], 'GET /requirements/r1/versions': [200, paged([requirement])],
    'POST /requirements/r1/mark-ready': () => ((current = { ...requirement, status: 'READY_FOR_GENERATION' }), [200, current]),
  });
  show('/requirements/r1');
  await heading('Checkout discount');
  expect(screen.getAllByText(/21/).length).toBeGreaterThan(0);
  await click('Mark ready');
  expect((await screen.findByRole('link', { name: 'Generate tests' })).getAttribute('href')).toBe('/requirements/r1/generate');
  expect(screen.queryByRole('button', { name: 'Delete draft' })).toBeNull();
});

test('deleting a draft asks first, then returns to the list', async () => {
  const calls = serve({ ...signedIn(), 'GET /requirements/r1': [200, requirement], 'GET /requirements/r1/versions': [200, paged([requirement])], 'DELETE /requirements/r1': [204], 'GET /requirements': [200, paged([])], 'GET /projects': [200, paged([project])] });
  show('/requirements/r1');
  await click('Delete draft');
  await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete draft' }));
  await heading('Requirements');
  expect(calls.filter((c) => c.method === 'DELETE')).toHaveLength(1);
});

test.each([['javascript:alert(1)', false], ['https://tracker.example/1', true], ['SHOP-12', false]])('source %s is a link: %s', async (sourceReference, link) => {
  serve({ ...signedIn(), 'GET /requirements/r1': [200, { ...requirement, sourceReference }], 'GET /requirements/r1/versions': [200, paged([])] });
  show('/requirements/r1');
  await heading('Checkout discount');
  expect(!!screen.queryByRole('link', { name: sourceReference })).toBe(link);
});

test('text from users is shown as text', async () => {
  const title = '<img src=x onerror=alert(1)>';
  serve({ ...signedIn(), 'GET /requirements/r1': [200, { ...requirement, title }], 'GET /requirements/r1/versions': [200, paged([])] });
  const { container } = show('/requirements/r1');
  await heading(title);
  expect(container.querySelector('img')).toBeNull();
});

test('a missing record says so', async () => {
  serve({ ...signedIn(), 'GET /requirements/r1': [404, refusal('NOT_FOUND', 'Not found')] });
  show('/requirements/r1');
  expect((await screen.findByRole('alert')).textContent).toContain('belongs to another workspace');
});

test('adding a member shows the temporary password once', async () => {
  const calls = serve({ ...signedIn(), ...members, 'POST /workspaces/w1/members': [201, { ...other, temporaryPassword: 'shown-once-123' }] });
  show('/settings/members');
  await fill('Email', 'other@releaseguard.example');
  await fill('Name', 'Other Person');
  await click('Add member');
  expect(await screen.findByText('shown-once-123')).toBeTruthy();
  expect(calls.find((c) => c.method === 'POST')!.body.role).toBe('QA_ENGINEER');
  await click('Hide');
  expect(screen.queryByText('shown-once-123')).toBeNull();
});

test('changing a role asks first and reports a refusal inside the dialog', async () => {
  serve({ ...signedIn(), ...members, 'PATCH /workspaces/w1/members/m1': [409, refusal('LAST_ADMIN', 'A workspace needs at least one active administrator.')] });
  show('/settings/members');
  await user.selectOptions(await box('Role of Test Lead'), 'VIEWER');
  await click('Change role');
  const dialog = screen.getByRole('dialog');
  await user.click(within(dialog).getByRole('button', { name: 'Change role' }));
  expect(await within(dialog).findByText(/at least one active administrator/)).toBeTruthy();
});

test('settings are read-only except for administrators, and limits are checked', async () => {
  const answers = { 'GET /settings/workspace': [200, me().workspace] as Answer, 'PATCH /settings/workspace': [200, { ...me().workspace, version: 1 }] as Answer };
  serve({ ...signedIn('QA_LEAD'), ...answers });
  show('/settings');
  expect((await box('Workspace name')).matches(':disabled')).toBe(true);
  cleanup();
  const calls = serve({ ...signedIn(), ...answers });
  show('/settings');
  await fill(/Run time limit/, '31');
  await click('Save settings');
  expect(screen.getByText('Use a whole number from 1 to 30.')).toBeTruthy();
  await fill(/Run time limit/, '20');
  await click('Save settings');
  expect(await screen.findByText('Saved.')).toBeTruthy();
  expect(calls.find((c) => c.method === 'PATCH')!.body).toMatchObject({ runTimeoutMinutes: 20, timezone: 'Asia/Kolkata', version: 0 });
});

test('a double click sends one request', async () => {
  let finish = () => {};
  const calls = serve({ ...signedIn(), ...members, 'POST /workspaces/w1/members': () => new Promise<Answer>((r) => (finish = () => r([201, other]))) });
  show('/settings/members');
  await fill('Email', 'other@releaseguard.example');
  await fill('Name', 'Other Person');
  await user.dblClick(screen.getByRole('button', { name: 'Add member' }));
  finish();
  await screen.findByText('Other Person is saved.');
  expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
});

const everything = {
  ...members, 'GET /projects': [200, paged([project])] as Answer, 'GET /projects/p1': [200, project] as Answer, 'GET /requirements': [200, paged([requirement])] as Answer,
  'GET /requirements/r1': [200, requirement] as Answer, 'GET /requirements/r1/versions': [200, paged([requirement])] as Answer, 'GET /settings/workspace': [200, me().workspace] as Answer,
  'GET /audit-events': [200, paged([{ id: 'a', entityType: 'PROJECT', action: 'PROJECT_CHANGED', actor: 'Test Lead', before: { name: 'A' }, after: { name: 'B' }, createdAt: '2026-12-20T20:00:00Z' }])] as Answer,
};
test.each([
  ['/projects', 'BuggyShop'], ['/projects/new', 'First environment'], ['/projects/p1', /name: A → B/], ['/projects/p1/edit', 'Project name'], ['/projects/p1/environments/e1', 'Base URL'],
  ['/requirements', 'Checkout discount'], ['/requirements/new', 'Title'], ['/requirements/r1', /name: A → B/], ['/requirements/r1/edit', 'AC-01'],
  ['/settings', 'Time zone'], ['/settings/members', 'Other Person'], ['/settings/audit', /name: A → B/], ['/account/password', 'New password'], ['signed out', 'Email'],
])('%s has no automatically detectable accessibility problems', async (path, text) => {
  serve({ ...everything, ...(path === 'signed out' ? { 'GET /auth/me': [401] as Answer } : signedIn()) });
  const { container } = show(path === 'signed out' ? '/' : path);
  await screen.findAllByText(text);
  const { violations } = await axe.run(container, { rules: { 'color-contrast': { enabled: false } } });
  expect(violations.map((v) => `${v.id}: ${v.nodes[0]?.html}`)).toEqual([]);
});

test('a form that is being saved keeps the focus on its button and is sent once', async () => {
  const { useForm } = await import('./ui');
  const { render, screen, fireEvent, act } = await import('@testing-library/react');
  let finish = () => {};
  let sent = 0;
  function Example() {
    const { form, busy, submit } = useForm(() => new Promise<void>((done) => { sent++; finish = done; }), () => {});
    return (
      <form ref={form} onSubmit={(e) => void submit(e)}>
        <button aria-disabled={busy || undefined}>Save example</button>
      </form>
    );
  }
  render(<Example />);
  const save = screen.getByRole('button', { name: 'Save example' });
  save.focus();
  fireEvent.click(save);
  fireEvent.click(save);
  expect(sent).toBe(1);
  expect(save.getAttribute('aria-disabled')).toBe('true');
  expect(document.activeElement).toBe(save);
  await act(async () => finish());
  expect(save.getAttribute('aria-disabled')).toBeNull();
});
