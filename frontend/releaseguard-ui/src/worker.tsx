import { useMutation, useQueryClient } from '@tanstack/react-query';
import { ApiError, api, type Environment } from './api';
import { useTime } from './session';

const CODES: Record<string, string> = {
  TARGET_NOT_ALLOWED: 'The Browser Worker does not accept this address. Its approved list may differ from Core’s.',
  HOST_NOT_FOUND: 'The host name was not found from the Browser Worker’s network.',
  ADDRESS_NOT_ALLOWED: 'The host name leads to a private or reserved address that is not approved.',
  CONNECTION_FAILED: 'The application did not accept a connection. Check that it is running.',
  REDIRECT_BLOCKED: 'The page sent the browser to an address that is not approved.',
  ROUTE_MOVED: 'This route sends visitors to another page. Discover that page, or use a journey.',
  PAGE_NOT_ALLOWED: 'This page is outside the allowed routes, or it is the health page.',
  NOT_A_PAGE: 'This route returns data, not a web page.',
  NO_RESPONSE: 'The application sent no answer.',
  TIMEOUT: 'The page took too long to load.',
  TIME_LIMIT_REACHED: 'The time limit was reached before this page could be read.',
  CERTIFICATE_INVALID: 'The application’s security certificate is not valid.',
  BROWSER_FAILED: 'The browser stopped unexpectedly. Try again.',
  ELEMENT_LIMIT_REACHED: 'Only the first 300 elements were kept.',
  NO_PAGE_READ: 'No page could be read.',
  WORKER_NO_ANSWER: 'The Browser Worker did not answer in time. Check that it is running.',
  TASK_EXPIRED: 'The request waited too long and was skipped. Try again.',
  REFERENCE_MISSING: 'a test account reference has no value on the server.',
  NOT_FOUND: 'the element was not found.',
  AMBIGUOUS: 'the element was found more than once.',
  FAILED: 'the browser could not do this.',
};

export function explain(code: string | null): string {
  if (!code) return '';
  const http = /^HTTP_(\d{3})$/.exec(code);
  if (http) return `The application answered with error ${http[1]}.`;
  const step = /^STEP_S(\d+)_(.+)$/.exec(code);
  if (step) return `Step ${step[1]}: ${explain(step[2] ?? null)}`;
  return CODES[code] ?? `Problem code ${code}.`;
}

export const waiting = (environments: Environment[]) => environments.some((e) => e.lastCheck?.status === 'PENDING');

export function LastCheck({ environment }: { environment: Environment }) {
  const time = useTime();
  const check = environment.lastCheck;
  return (
    <span role="status">
      {!check
        ? 'Never checked'
        : check.status === 'PENDING'
          ? 'Checking…'
          : `${check.status === 'SUCCEEDED' ? 'Reachable.' : explain(check.diagnosticCode)} ${time(check.completedAt ?? check.createdAt)}`}
      {check && check.status !== 'PENDING' && check.environmentVersion !== environment.configurationVersion && ' The settings have changed since.'}
    </span>
  );
}

export function CheckConnection({ environment }: { environment: Environment }) {
  const client = useQueryClient();
  const check = useMutation({
    mutationFn: () => api(`/environments/${environment.id}/connection-check`, 'POST'),
    onSettled: () => client.invalidateQueries({ queryKey: ['projects'] }),
  });
  const busy = check.isPending || environment.lastCheck?.status === 'PENDING';
  return (
    <>
      <button type="button" aria-disabled={busy || undefined} onClick={() => !busy && check.mutate()}>
        Check connection
      </button>
      {check.error && <span role="alert">{check.error instanceof ApiError ? check.error.message : 'Try again.'}</span>}
    </>
  );
}
