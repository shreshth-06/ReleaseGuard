import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { vi } from 'vitest';
import type { Coverage, Dashboard, Environment, Me, Paged, Project, Requirement, Role } from './api';
import { App } from './App';

export const me = (role: Role = 'ADMIN', change: Partial<Me> = {}): Me => ({
  user: { id: 'u1', email: 'lead@releaseguard.example', displayName: 'Test Lead' },
  role,
  mustChangePassword: false,
  workspace: { id: 'w1', name: 'Demo team', timezone: 'Asia/Kolkata', runTimeoutMinutes: 15, stepTimeoutSeconds: 15, version: 0 },
  workspaces: [{ id: 'w1', name: 'Demo team', role }],
  ...change,
});
export const environment: Environment = {
  id: 'e1', projectId: 'p1', name: 'QA', baseUrl: 'http://buggyshop:3001', allowedRoutePrefixes: ['/products'], healthCheckPath: '/health',
  browser: 'CHROMIUM', status: 'ACTIVE', credentialRefs: { QA_PASSWORD: 'env:RG_QA_PASSWORD' }, configurationVersion: 1, lastCheck: null, updatedAt: '2026-12-20T20:00:00Z', version: 3,
};
export const project: Project = {
  id: 'p1', projectKey: 'SHOP', name: 'BuggyShop', description: 'Demo shop', status: 'ACTIVE', owner: { id: 'u1', displayName: 'Test Lead' },
  environments: [environment], requirementCount: 1, testCaseCount: 0, latestRun: null, createdAt: '2026-12-20T20:00:00Z', updatedAt: '2026-12-20T20:00:00Z', version: 2,
};
export const requirement: Requirement = {
  id: 'r1', displayKey: 'SHOP-REQ-001', project: { id: 'p1', projectKey: 'SHOP', name: 'BuggyShop', status: 'ACTIVE' }, status: 'DRAFT', revision: 1,
  title: 'Checkout discount', description: 'As a customer, I want my coupon to apply once.', priority: 'HIGH', tags: ['checkout'], sourceReference: 'SHOP-12',
  acceptanceCriteria: [{ key: 'AC-01', description: 'The discount applies once.' }, { key: 'AC-02', description: 'A bad coupon shows an error.' }],
  author: 'Test Lead', createdAt: '2026-12-20T20:00:00Z', updatedAt: '2026-12-20T20:00:00Z', version: 4,
};
export const coverage: Coverage = {
  requirementId: 'r1', revision: 1, tests: [], generations: [], hints: [], generator: { provider: 'fake', model: 'simulated', simulated: true },
  criteria: [{ key: 'AC-01', description: 'The discount applies once.', tests: 0, approved: 0 }, { key: 'AC-02', description: 'A bad coupon shows an error.', tests: 0, approved: 0 }],
};
export const paged = <T,>(items: T[], change: Partial<Paged<T>> = {}): Paged<T> => ({ items, page: 0, size: 20, totalItems: items.length, totalPages: 1, ...change });

export const dashboard: Dashboard = {
  filter: { projectId: null, environment: null, from: null, to: null, timezone: 'Asia/Kolkata' }, generatedAt: '2026-12-20T20:00:00Z',
  projects: { total: 0, active: 0, connectionError: 0, archived: 0 }, environments: { total: 0, active: 0, connectionError: 0, disabled: 0 }, requirements: { total: 0, withApprovedTest: 0 },
  testCases: { total: 0, approved: 0, toReview: 0, draft: 0, rejected: 0 },
  runs: { counts: { total: 0, queued: 0, running: 0, passed: 0, failed: 0, error: 0, timedOut: 0, cancelled: 0, regression: 0 }, passRate: null },
  results: { counts: { total: 0, waiting: 0, passed: 0, failed: 0, timedOut: 0, error: 0, skipped: 0, cancelled: 0, passedOnRetry: 0 }, passRate: null },
  failures: { total: 0, categories: [], notClassified: 0 }, confirmedCauses: [], flaky: { total: 0, tests: [] }, investigationsToReview: 0,
  bugs: { total: 0, open: 0, inProgress: 0, resolved: 0, closed: 0, fixNotVerified: 0 },
  trend: Array.from({ length: 30 }, (_, n) => ({ day: new Date(Date.UTC(2026, 10, 21 + n)).toISOString().slice(0, 10), passed: 0, failed: 0, error: 0 })), recentRuns: [], health: [],
};

export type Answer = [status: number, body?: unknown] | Error;
export interface Call {
  method: string;
  path: string;
  body: any;
  headers: Record<string, string>;
}

export function serve(answers: Record<string, Answer | ((call: Call) => Answer | Promise<Answer>)>) {
  const calls: Call[] = [];
  const all: typeof answers = { 'GET /audit-events': [200, paged([])], 'GET /requirements/r1/coverage': [200, coverage], ...answers };
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init: RequestInit = {}) => {
      if (url === '/health/core') return new Response('{"status":"UP"}');
      const path = url.replace('/api/v1', '');
      const call = { method: init.method ?? 'GET', path, body: init.body ? JSON.parse(String(init.body)) : undefined, headers: init.headers as Record<string, string> };
      calls.push(call);
      const key = `${call.method} ${path.split('?')[0]}`;
      const entry = all[key];
      if (!entry) throw new Error(`Unexpected request: ${key}`);
      const answer = typeof entry === 'function' ? await entry(call) : entry;
      if (answer instanceof Error) throw answer;
      return new Response(answer[1] === undefined ? null : JSON.stringify(answer[1]), { status: answer[0] });
    }),
  );
  return calls;
}

export const refusal = (code: string, message: string, fieldErrors: { field: string; code: string; message: string }[] = []) => ({ code, message, fieldErrors, correlationId: 'c-1' });

export const show = (path = '/') =>
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter initialEntries={[path]}>
        <App />
      </MemoryRouter>
    </QueryClientProvider>,
  );
