import { cleanup, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { dashboard, me, paged, serve, show } from './testing';

const health = (answer: () => Promise<Response>) =>
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) => (url === '/health/core' ? answer() : Promise.resolve(new Response(JSON.stringify(me()))))),
  );

beforeEach(() => {
  serve({ 'GET /auth/me': [200, me()], 'GET /projects': [200, paged([])], 'GET /dashboard/summary': [200, dashboard] });
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

test('navigating moves focus to the content and updates the title', async () => {
  show();
  await userEvent.click(await screen.findByRole('link', { name: 'Projects' }));
  expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Projects');
  expect(document.activeElement).toBe(screen.getByRole('main'));
  expect(document.title).toBe('Projects | ReleaseGuard AI Testing');
});

test('unknown address shows page not found', async () => {
  show('/nope');
  expect((await screen.findByRole('heading', { level: 1 })).textContent).toBe('Page not found');
});

test('Escape closes the menu and returns focus', async () => {
  show();
  const button = await screen.findByRole('button', { name: /menu/i });
  await userEvent.click(button);
  expect(button.getAttribute('aria-expanded')).toBe('true');
  await userEvent.keyboard('{Escape}');
  expect(button.getAttribute('aria-expanded')).toBe('false');
  expect(document.activeElement).toBe(button);
});

test.each([
  ['ready', () => Promise.resolve(new Response('{"status":"UP"}')), 'Core service is ready'],
  ['not ready', () => Promise.resolve(new Response('{"status":"DOWN"}', { status: 503 })), 'Core service is not ready'],
  ['unreachable', () => Promise.reject(new TypeError('offline')), 'Core service is unreachable'],
])('status reports Core as %s', async (_name, answer, text) => {
  health(answer);
  show('/nope');
  expect(await screen.findByText(text)).toBeTruthy();
});

test('has no automatically detectable accessibility violations', async () => {
  const { container } = show();
  await screen.findByText('Core service is ready');
  const { violations } = await axe.run(container, { rules: { 'color-contrast': { enabled: false } } });
  expect(violations.map((v) => v.id)).toEqual([]);
});
