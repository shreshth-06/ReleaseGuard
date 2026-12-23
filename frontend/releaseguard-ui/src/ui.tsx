import { useEffect, useId, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { Link, useSearchParams } from 'react-router';
import { ApiError, type Errors, type Paged } from './api';

export function Header({ title, lead, children }: { title: string; lead?: ReactNode; children?: ReactNode }) {
  useEffect(() => {
    document.title = `${title} | ReleaseGuard AI Testing`;
  }, [title]);
  return (
    <div className="page-header">
      <div>
        <h1>{title}</h1>
        {lead && <p className="lead">{lead}</p>}
      </div>
      {children && <div className="actions">{children}</div>}
    </div>
  );
}

export const Loading = () => (
  <p role="status" className="card empty">
    Loading…
  </p>
);

export function Failure({ error, retry }: { error: Error; retry?: () => void }) {
  const missing = error instanceof ApiError && error.status === 404;
  return (
    <section className="card empty" role="alert">
      <h2>{missing ? 'Not found' : 'This could not be loaded'}</h2>
      <p>{missing ? 'It may have been deleted, or it belongs to another workspace.' : error.message}</p>
      {error instanceof ApiError && error.correlationId && !missing && <p className="small">Reference: {error.correlationId}</p>}
      {retry && !missing && (
        <p>
          <button type="button" onClick={retry}>
            Try again
          </button>
        </p>
      )}
    </section>
  );
}

export const NoAccess = () => (
  <section className="card empty">
    <h2>You do not have access to this</h2>
    <p>Ask a workspace administrator if you need it.</p>
  </section>
);

const words = (value: string) => value.charAt(0) + value.slice(1).toLowerCase().replaceAll('_', ' ');
const NAMES: Record<string, string> = {
  QA: 'QA',
  QA_LEAD: 'QA lead',
  QA_ENGINEER: 'QA engineer',
  READY_FOR_GENERATION: 'Ready for generation',
  TRACE_ZIP: 'Browser trace',
  PENDING_CLASSIFICATION: 'Waiting for the model',
  CLASSIFIED: 'Waiting for the AI',
  ANALYSIS_PENDING: 'The AI is answering',
  RERUN: 'Run again',
  BUG: 'Bug report',
  NOT_RESOLVED: 'Not resolved yet',
  DECISION_NEEDED: 'Waiting for a decision',
  INCONCLUSIVE: 'Not conclusive',
  NOT_CHECKED: 'Not checked yet',
};
export const label = (value: string) => NAMES[value] ?? words(value);
export const Badge = ({ value }: { value: string }) => <span className={`badge ${value.toLowerCase()}`}>{label(value)}</span>;

interface FieldProps {
  label: string;
  name: string;
  errors: Errors;
  hint?: ReactNode;
  required?: boolean;
  children: (props: {
    id: string;
    name: string;
    'aria-required'?: boolean;
    'aria-invalid'?: boolean;
    'aria-describedby'?: string;
  }) => ReactNode;
}

export function Field({ label: text, name, errors, hint, required, children }: FieldProps) {
  const id = useId();
  const error = errors[name];
  const describedBy = [hint && `${id}-hint`, error && `${id}-error`].filter(Boolean).join(' ');
  return (
    <div className="field">
      <label htmlFor={id}>
        {text}
        {!required && <span className="optional"> (optional)</span>}
      </label>
      {hint && (
        <div id={`${id}-hint`} className="hint">
          {hint}
        </div>
      )}
      {children({
        id,
        name,
        ...(required && { 'aria-required': true }),
        ...(error && { 'aria-invalid': true }),
        ...(describedBy && { 'aria-describedby': describedBy }),
      })}
      {error && (
        <div id={`${id}-error`} className="error">
          {error}
        </div>
      )}
    </div>
  );
}

export function useForm<T>(send: () => Promise<T>, done: (result: T) => void) {
  const [errors, setErrors] = useState<Errors>({});
  const [problem, setProblem] = useState<ApiError | null>(null);
  const [busy, setBusy] = useState(false);
  const running = useRef(false);
  const form = useRef<HTMLFormElement>(null);

  useEffect(() => {
    if (problem || Object.keys(errors).length) {
      (form.current?.querySelector<HTMLElement>('[aria-invalid=true]') ?? form.current?.querySelector<HTMLElement>('.problem'))?.focus();
    }
  }, [errors, problem]);

  async function submit(event?: FormEvent, found: Errors = {}) {
    event?.preventDefault();
    if (running.current) return;
    setProblem(null);
    setErrors(found);
    if (Object.keys(found).length) return;
    running.current = true;
    setBusy(true);
    try {
      done(await send());
    } catch (e) {
      const error = e instanceof ApiError ? e : new ApiError(0, 'UNKNOWN', 'Something went wrong. Try again.');
      setErrors(error.fields);
      setProblem(error);
    } finally {
      running.current = false;
      setBusy(false);
    }
  }
  return { form, errors, problem, busy, submit };
}

export function Problem({ problem, errors = {}, shown = [], reload }: { problem: ApiError | null; errors?: Errors; shown?: string[]; reload?: () => void }) {
  if (!problem) return null;
  const hidden = Object.entries(errors).filter(([name]) => !shown.some((s) => name === s || name.startsWith(`${s}[`) || name.startsWith(`${s}.`)));
  return (
    <div className="problem" role="alert" tabIndex={-1}>
      <p>{problem.message}</p>
      {hidden.length > 0 && (
        <ul>
          {hidden.map(([name, message]) => (
            <li key={name}>
              {name}: {message}
            </li>
          ))}
        </ul>
      )}
      {problem.code === 'STALE_UPDATE' && reload && (
        <button type="button" onClick={reload}>
          Load the latest version and discard my changes
        </button>
      )}
    </div>
  );
}

export const length = (value: string, min: number, max: number) => {
  const size = [...value.trim()].length;
  if (size === 0 && min > 0) return 'This is required.';
  if (size < min) return `Use at least ${min} characters.`;
  return size > max ? `Use at most ${max} characters.` : undefined;
};

export const found = (errors: Record<string, string | undefined>): Errors =>
  Object.fromEntries(Object.entries(errors).filter((e): e is [string, string] => e[1] !== undefined));

export function useKeepFocus() {
  useEffect(() => {
    let last: Element | null = null;
    const remember = (e: FocusEvent) => (last = e.target as Element);
    const observer = new MutationObserver(() => {
      const main = document.querySelector('main');
      if (!last || last.isConnected || !main || document.activeElement !== document.body) return;
      last = null;
      main.focus({ preventScroll: true });
    });
    document.addEventListener('focusin', remember);
    observer.observe(document.body, { childList: true, subtree: true });
    return () => {
      document.removeEventListener('focusin', remember);
      observer.disconnect();
    };
  }, []);
}

export function Confirm({ action, title, children, run, danger }: { action: string; title: string; children: ReactNode; run: () => Promise<unknown>; danger?: boolean }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const heading = useId();
  const { form, problem, busy, submit } = useForm(run, () => dialog.current?.close());
  return (
    <>
      <button type="button" className={danger ? 'danger' : undefined} onClick={() => dialog.current?.showModal()}>
        {action}
      </button>
      <dialog ref={dialog} aria-labelledby={heading}>
        <form ref={form} onSubmit={(e) => void submit(e)}>
          <h2 id={heading}>{title}</h2>
          {children}
          <Problem problem={problem} />
          <div className="actions">
            <button type="button" onClick={() => dialog.current?.close()}>
              Cancel
            </button>
            <button className={danger ? 'danger' : 'primary'} aria-disabled={busy || undefined}>
              {action}
            </button>
          </div>
        </form>
      </dialog>
    </>
  );
}

export function useFilters(names: string[]) {
  const [params, setParams] = useSearchParams();
  const set = (name: string, value: string) =>
    setParams((old) => {
      const next = new URLSearchParams(old);
      if (value) next.set(name, value);
      else next.delete(name);
      if (name !== 'page') next.delete('page');
      return next;
    });
  const query = new URLSearchParams();
  for (const name of [...names, 'page', 'sort']) {
    const value = params.get(name);
    if (value) query.set(name, value);
  }
  return {
    get: (name: string) => params.get(name) ?? '',
    set,
    query: query.toString(),
    active: names.some((name) => params.get(name)),
    clear: () => setParams({}),
  };
}
export type Filters = ReturnType<typeof useFilters>;

export function Search({ filters, text }: { filters: Filters; text: string }) {
  return (
    <form
      role="search"
      key={filters.get('q')}
      onSubmit={(e) => {
        e.preventDefault();
        filters.set('q', String(new FormData(e.currentTarget).get('q')).trim());
      }}
    >
      <input type="search" name="q" aria-label={text} placeholder={text} defaultValue={filters.get('q')} maxLength={200} />
      <button>Search</button>
    </form>
  );
}

export function Choice({ filters, name, text, options }: { filters: Filters; name: string; text: string; options: [string, string][] }) {
  return (
    <label className="choice">
      {text}
      <select value={filters.get(name)} onChange={(e) => filters.set(name, e.target.value)}>
        <option value="">All</option>
        {options.map(([value, shown]) => (
          <option key={value} value={value}>
            {shown}
          </option>
        ))}
      </select>
    </label>
  );
}

export function Pages({ of, data, go }: { of: string; data: Paged<unknown>; go: (page: number) => void }) {
  return (
    <nav className="pages" aria-label={`Pages of ${of}`}>
      <span>
        {data.totalItems} {data.totalItems === 1 ? 'result' : 'results'}
        {data.totalPages > 1 && `, page ${data.page + 1} of ${data.totalPages}`}
      </span>
      {data.totalPages > 1 && (
        <span className="actions">
          <button type="button" disabled={data.page === 0} onClick={() => go(data.page - 1)}>
            Previous
          </button>
          <button type="button" disabled={data.page + 1 >= data.totalPages} onClick={() => go(data.page + 1)}>
            Next
          </button>
        </span>
      )}
    </nav>
  );
}

export const Table = ({ caption, head, children }: { caption: string; head: string[]; children: ReactNode }) => (
  <div className="table-wrap" tabIndex={0} role="region" aria-label={caption}>
    <table>
      <caption className="hidden">{caption}</caption>
      <thead>
        <tr>
          {head.map((h) => (
            <th key={h} scope="col">
              {h}
            </th>
          ))}
        </tr>
      </thead>
      <tbody>{children}</tbody>
    </table>
  </div>
);

export const Button = ({ to, children, primary }: { to: string; children: ReactNode; primary?: boolean }) => (
  <Link to={to} className={primary ? 'button primary' : 'button'}>
    {children}
  </Link>
);
