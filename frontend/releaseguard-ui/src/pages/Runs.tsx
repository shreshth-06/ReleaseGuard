import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router';
import {
  api,
  type Artifact,
  type Paged,
  type Project,
  type Reason,
  type RunStatus,
  type Investigation,
  type StepResult,
  type TestAttempt,
  type Classification,
  type TestCaseRow,
  type TestResult,
  type TestRun,
  type TestRunCase,
  type TestRunDetail,
  type TestRunPage,
} from '../api';
import { canWrite, useSession, useTime } from '../session';
import { Badge, Button, Choice, Confirm, Failure, Field, found, Header, label, Loading, NoAccess, Pages, Problem, Search, Table, useFilters, useForm } from '../ui';
import { CheckConnection, explain, LastCheck, waiting } from '../worker';
import { Activity } from './Activity';
import { actionName } from './ApplicationMap';

const STATUSES: RunStatus[] = ['QUEUED', 'RUNNING', 'PASSED', 'FAILED', 'ERROR', 'TIMED_OUT', 'CANCELLED'];
export const sourcePath = { BUG: '/bugs', REQUIREMENT: '/requirements', TEST_CASE: '/test-cases' } as const;
const going = (run: { status: RunStatus }) => run.status === 'QUEUED' || run.status === 'RUNNING';
const MOST = 50;

const REASONS: Record<string, string> = {
  WORKER_LOST: 'The Browser Worker stopped answering. Results that arrived before are kept.',
  REQUEST_LOST: 'The Browser Worker received this run but never started it. Run it again.',
  RESULTS_MISSING: 'The run ended, but some of its results never arrived.',
  WORKER_STOPPED: 'The Browser Worker was stopped during the run.',
  WORKER_FAILED: 'The Browser Worker had an internal problem.',
  RUN_EXPIRED: 'The run waited for more than a day, so it was not carried out. Start it again.',
  RUN_TIME_LIMIT: 'The time limit of the whole run was reached.',
  SECRET_FOUND: 'Withheld by the security scan: it may show a password or token.',
  TOO_LARGE: 'Withheld: the file was too large to check.',
  UNREADABLE: 'Withheld: the file could not be checked completely.',
  SCAN_TIMEOUT: 'Withheld: checking the file took too long.',
  STORAGE_UNAVAILABLE: 'Not saved: the evidence store did not answer.',
  CAPTURE_DISABLED: 'Switched off for this run.',
  CAPTURE_FAILED: 'The browser could not record it.',
  SIGN_IN_PHASE: 'Not taken while account details were on the page.',
};
const why = (code: string | null) => (code ? (REASONS[code] ?? explain(code)) : '');

function lasted(ms: number | null) {
  if (ms === null) return '–';
  if (ms < 10_000) return `${(ms / 1000).toFixed(1)} s`;
  const s = Math.round(ms / 1000);
  return s < 60 ? `${s} s` : `${Math.floor(s / 60)} min ${s % 60} s`;
}

export function useOnce() {
  const last = useRef({ body: '', key: '' });
  return (body: object) => {
    const text = JSON.stringify(body);
    if (last.current.body !== text) last.current = { body: text, key: [...crypto.getRandomValues(new Uint8Array(16))].map((b) => b.toString(16).padStart(2, '0')).join('') };
    return last.current.key;
  };
}

export function Runs() {
  const { me } = useSession();
  const time = useTime();
  const filters = useFilters(['q', 'projectId', 'status', 'environment', 'startedBy', 'trigger', 'from', 'to']);
  const projects = useQuery({ queryKey: ['projects', 'options', ''], queryFn: () => api<Paged<Project>>('/projects?size=100&sort=name') });
  const { data, error, refetch } = useQuery({
    queryKey: ['test-runs', 'list', filters.query],
    queryFn: () => api<TestRunPage>(`/test-runs?${filters.query}`),
    placeholderData: keepPreviousData,
    refetchInterval: (q) => (q.state.data?.items.some(going) ? 3000 : 15_000),
  });
  const n = (...statuses: RunStatus[]) => statuses.reduce((sum, s) => sum + (data?.counts[s] ?? 0), 0);
  const exported = new URLSearchParams(filters.query);
  exported.delete('page');
  return (
    <>
      <Header title="Execution centre" lead="Every test run, with its results and evidence.">
        <a className="button" href={`/api/v1/test-runs/export?${exported}`} download>
          Export CSV
        </a>
        {canWrite(me.role) && (
          <Button to="/executions/new" primary>
            New test run
          </Button>
        )}
      </Header>
      {data && (
        <ul className="metrics" aria-label="Runs by status">
          {([['Queued', n('QUEUED')], ['Running', n('RUNNING')], ['Passed', n('PASSED')], ['Failed', n('FAILED')], ['Error or timed out', n('ERROR', 'TIMED_OUT')]] as const).map(([name, count]) => (
            <li key={name}>
              <strong>{count}</strong> {name}
            </li>
          ))}
        </ul>
      )}
      <div className="filters">
        <Search filters={filters} text="Search run ID or project" />
        <Choice filters={filters} name="projectId" text="Project" options={projects.data?.items.map((p) => [p.id, p.name]) ?? []} />
        <Choice filters={filters} name="status" text="Status" options={STATUSES.map((s) => [s, label(s)])} />
        <Choice filters={filters} name="environment" text="Environment" options={['DEVELOPMENT', 'QA', 'STAGING'].map((e) => [e, label(e)])} />
        <Choice filters={filters} name="startedBy" text="Started by" options={data?.people.map((p) => [p.id, p.displayName]) ?? []} />
        <Choice filters={filters} name="trigger" text="Kind" options={['MANUAL', 'RERUN', 'REGRESSION'].map((t) => [t, label(t)])} />
        {(['from', 'to'] as const).map((name) => (
          <label key={name} className="choice">
            {name === 'from' ? 'From' : 'To'}
            <input type="date" value={filters.get(name)} onChange={(e) => filters.set(name, e.target.value)} />
          </label>
        ))}
      </div>
      {error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data ? (
        <Loading />
      ) : data.items.length === 0 ? (
        <section className="card empty">
          <h2>{filters.active ? 'No matching runs' : 'No test runs yet'}</h2>
          <p>{filters.active ? 'Try a different search or filter.' : canWrite(me.role) ? 'Approve a test case, then start the first run.' : 'Runs appear here when somebody starts one.'}</p>
          {filters.active && (
            <button type="button" onClick={filters.clear}>
              Clear filters
            </button>
          )}
        </section>
      ) : (
        <>
          <Table caption="Test runs" head={['Run', 'Project', 'Environment', 'Tests', 'Passed', 'Failed', 'Status', 'Duration', 'Started by', 'Started']}>
            {data.items.map((r) => (
              <tr key={r.id}>
                <th scope="row">
                  <Link to={`/executions/${r.id}`}>{r.displayKey}</Link>
                  {r.regressionFor && <div className="small">Regression for {r.regressionFor.displayKey}</div>}
                </th>
                <td>{r.project.name}</td>
                <td>{label(r.environment.name)}</td>
                <td>{r.counts.total}</td>
                <td>{r.counts.passed}</td>
                <td>{r.counts.failed}</td>
                <td>
                  <Badge value={r.status} />
                </td>
                <td className="nowrap">{lasted(r.durationMs)}</td>
                <td>{r.startedBy.displayName}</td>
                <td className="nowrap">{time(r.startedAt ?? r.queuedAt)}</td>
              </tr>
            ))}
          </Table>
          <Pages of="test runs" data={data} go={(page) => filters.set('page', page ? String(page) : '')} />
        </>
      )}
    </>
  );
}

const whole = (value: string, min: number, max: number) => (/^\d+$/.test(value.trim()) && Number(value) >= min && Number(value) <= max ? undefined : `Use a whole number from ${min} to ${max}.`);

export function NewRun() {
  const { me, workspace } = useSession();
  const [params] = useSearchParams();
  const navigate = useNavigate();
  const client = useQueryClient();
  const once = useOnce();
  const [projectId, setProject] = useState(params.get('projectId') ?? '');
  const [environmentId, setEnvironment] = useState(params.get('environmentId') ?? '');
  const [chosen, setChosen] = useState<string[]>(params.getAll('test'));
  const [text, setText] = useState('');
  const [retries, setRetries] = useState('1');
  const [step, setStep] = useState(String(workspace.stepTimeoutSeconds));
  const [overall, setOverall] = useState(String(workspace.runTimeoutMinutes));
  const [screenshots, setScreenshots] = useState(true);
  const [trace, setTrace] = useState(true);
  const [summary, setSummary] = useState(true);
  const [note, setNote] = useState('');
  const projects = useQuery({
    queryKey: ['projects', 'options', 'run'],
    queryFn: () => api<Paged<Project>>('/projects?size=100&sort=name'),
    refetchInterval: (q) => (q.state.data?.items.some((p) => waiting(p.environments)) ? 2000 : false),
  });
  const active = projects.data?.items.filter((p) => p.status !== 'ARCHIVED') ?? [];
  const project = active.find((p) => p.id === projectId);
  const environments = project?.environments.filter((e) => e.status !== 'DISABLED') ?? [];
  const environment = environments.find((e) => e.id === environmentId) ?? (environments.length === 1 ? environments[0] : undefined);
  const tests = useQuery({
    queryKey: ['test-cases', 'runnable', projectId, environment?.id, text],
    queryFn: () => api<Paged<TestCaseRow>>(`/test-cases?${new URLSearchParams({ projectId, environmentId: environment!.id, status: 'APPROVED', size: '100', sort: 'displayKey', ...(text.trim() && { q: text.trim() }) })}`),
    enabled: !!environment,
    placeholderData: keepPreviousData,
  });
  const body = {
    projectId,
    environmentId: environment?.id,
    testCaseVersionIds: chosen,
    browser: 'CHROMIUM',
    executionMode: 'SEQUENTIAL',
    retryCount: Number(retries),
    stepTimeoutSeconds: Number(step),
    overallTimeoutSeconds: Number(overall) * 60,
    captureScreenshots: screenshots,
    captureTrace: trace,
    captureConsoleNetworkSummary: summary,
    runNote: note,
  };
  const { form, errors, problem, busy, submit } = useForm(
    () => api<{ runId: string }>('/test-runs', 'POST', body, once(body)),
    ({ runId }) => {
      void client.invalidateQueries({ queryKey: ['test-runs'] });
      void client.invalidateQueries({ queryKey: ['projects'] });
      void navigate(`/executions/${runId}`);
    },
  );
  if (!canWrite(me.role)) return <NoAccess />;
  const check = environment?.lastCheck;
  const connected = environment?.status === 'ACTIVE' && check?.status === 'SUCCEEDED' && check.environmentVersion === environment.configurationVersion;
  const choose = (id: string, on: boolean) => setChosen(on ? [...chosen, id] : chosen.filter((c) => c !== id));
  const listed = tests.data?.items ?? [];
  return (
    <>
      <Header title="New test run" lead="Approved tests run one after another in Chromium. Each starts with a clean browser." />
      {projects.error ? (
        <Failure error={projects.error} retry={() => void projects.refetch()} />
      ) : !projects.data ? (
        <Loading />
      ) : (
        <form
          ref={form}
          className="card narrow"
          noValidate
          onSubmit={(e) =>
            void submit(
              e,
              found({
                projectId: project ? undefined : 'Choose a project.',
                environmentId: !project || environment ? undefined : 'Choose an environment.',
                testCaseVersionIds: chosen.length === 0 ? 'Choose at least one test.' : chosen.length > MOST ? `Choose at most ${MOST} tests.` : undefined,
                stepTimeoutSeconds: whole(step, 1, 60),
                overallTimeoutSeconds: whole(overall, 1, 30),
              }),
            )
          }
        >
          <Problem problem={problem} errors={errors} shown={['projectId', 'environmentId', 'retryCount', 'stepTimeoutSeconds', 'overallTimeoutSeconds', 'runNote']} />
          <Field label="Project" name="projectId" errors={errors} required>
            {(p) => (
              <select
                {...p}
                value={projectId}
                onChange={(e) => {
                  setProject(e.target.value);
                  setEnvironment('');
                  setChosen([]);
                }}
              >
                <option value="">Choose</option>
                {active.map((x) => (
                  <option key={x.id} value={x.id}>
                    {x.name}
                  </option>
                ))}
              </select>
            )}
          </Field>
          <Field label="Environment" name="environmentId" errors={errors} required>
            {(p) => (
              <select
                {...p}
                value={environment?.id ?? ''}
                onChange={(e) => {
                  setEnvironment(e.target.value);
                  setChosen([]);
                }}
              >
                <option value="">Choose</option>
                {environments.map((x) => (
                  <option key={x.id} value={x.id}>
                    {label(x.name)}: {x.baseUrl}
                  </option>
                ))}
              </select>
            )}
          </Field>
          {environment && !connected && (
            <div className="notice">
              <p>
                This environment has to be reached once with its current settings before tests can run. <LastCheck environment={environment} />
              </p>
              <CheckConnection environment={environment} />
            </div>
          )}
          <fieldset>
            <legend>Tests</legend>
            {!environment ? (
              <p>Choose a project and an environment first.</p>
            ) : tests.error ? (
              <Failure error={tests.error} retry={() => void tests.refetch()} />
            ) : !tests.data ? (
              <Loading />
            ) : (
              <>
                <input type="search" aria-label="Find a test" placeholder="Find a test" maxLength={200} value={text} onChange={(e) => setText(e.target.value)} onKeyDown={(e) => e.key === 'Enter' && e.preventDefault()} />
                {listed.length === 0 ? (
                  <p>{text ? 'No approved test matches.' : 'No approved tests for this environment. Review and approve one first.'}</p>
                ) : (
                  <div className="pick" tabIndex={0} role="group" aria-label="Approved tests">
                    {listed.map((t) => (
                      <label key={t.id} className="tick">
                        <input type="checkbox" checked={chosen.includes(t.versionId)} onChange={(e) => choose(t.versionId, e.target.checked)} />
                        <span>
                          {t.displayKey}: {t.title} <span className="small">version {t.versionNumber}</span>
                        </span>
                      </label>
                    ))}
                  </div>
                )}
                <div className="actions">
                  <span role="status">
                    {chosen.length} of at most {MOST} chosen
                  </span>
                  {listed.length > 0 && (
                    <button type="button" onClick={() => setChosen([...new Set([...chosen, ...listed.map((t) => t.versionId)])])}>
                      Choose all shown
                    </button>
                  )}
                  {chosen.length > 0 && (
                    <button type="button" onClick={() => setChosen([])}>
                      Clear
                    </button>
                  )}
                </div>
                {tests.data.totalItems > listed.length && <p className="small">The first {listed.length} tests are shown. Search to find others.</p>}
              </>
            )}
            {errors.testCaseVersionIds && (
              <p className="problem" role="alert" tabIndex={-1}>
                {errors.testCaseVersionIds}
              </p>
            )}
          </fieldset>
          <Field label="Retries" name="retryCount" errors={errors} required hint="A test that does not pass is tried again. The first failure stays visible.">
            {(p) => (
              <select {...p} value={retries} onChange={(e) => setRetries(e.target.value)}>
                {['0', '1', '2'].map((r) => (
                  <option key={r}>{r}</option>
                ))}
              </select>
            )}
          </Field>
          <Field label="Step time limit, in seconds" name="stepTimeoutSeconds" errors={errors} required hint="1 to 60. A step never waits longer than its own approved time.">
            {(p) => <input {...p} inputMode="numeric" value={step} onChange={(e) => setStep(e.target.value)} />}
          </Field>
          <Field label="Run time limit, in minutes" name="overallTimeoutSeconds" errors={errors} required hint="1 to 30, for all tests together.">
            {(p) => <input {...p} inputMode="numeric" value={overall} onChange={(e) => setOverall(e.target.value)} />}
          </Field>
          <fieldset>
            <legend>Evidence</legend>
            {([['Screenshots', screenshots, setScreenshots], ['Browser trace', trace, setTrace], ['Console and network summary', summary, setSummary]] as const).map(([name, on, set]) => (
              <label key={name} className="tick">
                <input type="checkbox" checked={on} onChange={(e) => set(e.target.checked)} /> {name}
              </label>
            ))}
            <p className="small">Every file is scanned for passwords and tokens before it is saved. A file that fails the scan is thrown away.</p>
          </fieldset>
          <Field label="Run note" name="runNote" errors={errors} hint="Up to 500 characters.">
            {(p) => <textarea {...p} rows={2} maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />}
          </Field>
          <div className="actions">
            <Button to="/executions">Cancel</Button>
            <button className="primary" aria-disabled={busy || undefined}>
              Start run
            </button>
          </div>
        </form>
      )}
    </>
  );
}

function useLive(id: string, live: boolean) {
  const client = useQueryClient();
  useEffect(() => {
    if (!live || typeof EventSource === 'undefined') return;
    const source = new EventSource(`/api/v1/test-runs/${id}/events`);
    let timer: ReturnType<typeof setTimeout> | undefined;
    source.addEventListener('run', () => {
      timer ??= setTimeout(() => {
        timer = undefined;
        void client.invalidateQueries({ queryKey: ['test-runs', id] });
      }, 250);
    });
    return () => {
      clearTimeout(timer);
      source.close();
    };
  }, [id, live, client]);
}

export function RunDetail() {
  const { id = '' } = useParams();
  const { me } = useSession();
  const time = useTime();
  const navigate = useNavigate();
  const client = useQueryClient();
  const once = useOnce();
  const { data, error, refetch } = useQuery({
    queryKey: ['test-runs', id],
    queryFn: () => api<TestRunDetail>(`/test-runs/${id}`),
    refetchInterval: (q) => (q.state.data && going(q.state.data.summary) ? 4000 : false),
  });
  const live = !!data && going(data.summary);
  useLive(id, live);
  useEffect(() => {
    if (!live) for (const key of ['audit', 'projects', 'bugs', 'regression', 'dashboard']) void client.invalidateQueries({ queryKey: [key] });
  }, [live, client]);
  if (error) return <Failure error={error} retry={() => void refetch()} />;
  if (!data) return <Loading />;
  const { summary: r, settings: s, cases } = data;
  const may = canWrite(me.role);
  const first = cases.find((c) => c.status === 'RUNNING') ?? cases.find((c) => !['PASSED', 'QUEUED', 'SKIPPED', 'CANCELLED'].includes(c.status));
  return (
    <>
      <Header title={r.displayKey} lead={`${r.project.name}, ${label(r.environment.name)}`}>
        {may && live && !r.cancelRequested && (
          <Confirm danger action="Cancel run" title={`Cancel ${r.displayKey}?`} run={() => api(`/test-runs/${id}/cancel`, 'POST').then(() => client.invalidateQueries({ queryKey: ['test-runs'] }))}>
            <p>The browser is stopped. Results that are already there are kept.</p>
          </Confirm>
        )}
        {!live && <Report run={data} />}
        {may && !live && (
          <Confirm
            action="Run again"
            title={`Run ${r.displayKey} again?`}
            run={async () => {
              const { runId } = await api<{ runId: string }>(`/test-runs/${id}/rerun`, 'POST', undefined, once({ id }));
              void client.invalidateQueries({ queryKey: ['test-runs'] });
              void navigate(`/executions/${runId}`);
            }}
          >
            <p>A new run starts with the same approved tests and settings. This one stays as it is.</p>
          </Confirm>
        )}
      </Header>
      <p role="status" className={live || r.errorCode ? 'notice' : 'hidden'}>
        {r.cancelRequested && live
          ? 'Cancelling…'
          : data.notice === 'MESSAGING_UNAVAILABLE'
            ? 'The run is saved and waits. Kafka cannot be reached right now; it starts by itself when Kafka is back.'
            : data.notice === 'WAITING_FOR_WORKER'
              ? 'The run is waiting for the Browser Worker longer than usual. Check that it is running.'
              : r.status === 'QUEUED'
                ? 'Waiting for the Browser Worker.'
                : r.status === 'RUNNING'
                  ? 'Running. This page updates by itself.'
                  : `${label(r.status)}. ${why(r.errorCode)}`}
      </p>
      <ul className="metrics" aria-label="Tests by result">
        {([['Tests', r.counts.total], ['Passed', r.counts.passed], ['Failed', r.counts.failed], ['Error or timed out', r.counts.error + r.counts.timedOut], ['Skipped or cancelled', r.counts.skipped + r.counts.cancelled]] as const).map(([name, count]) => (
          <li key={name}>
            <strong>{count}</strong> {name}
          </li>
        ))}
      </ul>
      <section className="card pad">
        <h2>Run</h2>
        <dl>
          <dt>Status</dt>
          <dd>
            <Badge value={r.status} />
          </dd>
          <dt>Started by</dt>
          <dd>
            {r.startedBy.displayName}, {time(r.queuedAt)}
            {r.rerunOf && (
              <>
                , again after <Link to={`/executions/${r.rerunOf.id}`}>{r.rerunOf.displayKey}</Link>
              </>
            )}
          </dd>
          {r.regressionFor && (
            <>
              <dt>Regression run for</dt>
              <dd>
                <Link to={`${sourcePath[r.regressionFor.type]}/${r.regressionFor.id}`}>{r.regressionFor.displayKey}</Link>
                {r.regressionFor.type === 'BUG' && !live && '. What the results mean for the fix is decided there.'}
              </dd>
            </>
          )}
          <dt>Started</dt>
          <dd>{r.startedAt ? time(r.startedAt) : 'Not yet'}</dd>
          <dt>Ended</dt>
          <dd>{r.completedAt ? `${time(r.completedAt)}, after ${lasted(r.durationMs)}` : 'Not yet'}</dd>
          <dt>Application build</dt>
          <dd>{data.buildLabel ?? 'Not reported'}</dd>
          <dt>Settings</dt>
          <dd>
            {label(s.browser)}, {s.retryCount} {s.retryCount === 1 ? 'retry' : 'retries'}, at most {s.stepTimeoutSeconds} s per step and {Math.round(s.overallTimeoutSeconds / 60)} min in all
          </dd>
          {data.runNote && (
            <>
              <dt>Note</dt>
              <dd className="story">{data.runNote}</dd>
            </>
          )}
        </dl>
      </section>
      <section className="card pad">
        <h2>Results</h2>
        {cases.map((c) => (
          <CaseResult key={c.resultId} c={c} run={r} reasons={data.reasons[c.testCaseVersionId]} suggested={c.resultId === first?.resultId} />
        ))}
      </section>
      <Activity filter={`entityId=${id}`} />
    </>
  );
}

function CaseResult({ c, run, reasons, suggested }: { c: TestRunCase; run: TestRun; reasons?: Reason[]; suggested: boolean }) {
  const [choice, setChoice] = useState<boolean | null>(null);
  const open = choice ?? suggested;
  return (
    <details open={open}>
      <summary
        onClick={(e) => {
          e.preventDefault();
          setChoice(!open);
        }}
      >
        <Badge value={c.status} /> {c.displayKey}: {c.title}{' '}
        <span className="small">
          {c.attempts > 1 && `${c.attempts} tries, `}
          {lasted(c.durationMs)}
          {c.passedOnRetry && ', passed on a retry'}
        </span>
      </summary>
      {reasons && <p className="small wrap">Why it is here: {reasons.map((x) => x.text).join(' ')}</p>}
      {c.failureSummary && <p className="wrap">{c.failureSummary}</p>}
      {open && <Attempts c={c} run={run} />}
    </details>
  );
}

function Attempts({ c, run }: { c: TestRunCase; run: TestRun }) {
  const { me } = useSession();
  const key = ['test-runs', run.id, c.resultId];
  const result = useQuery({ queryKey: key, queryFn: () => api<TestResult>(`/test-results/${c.resultId}`), placeholderData: keepPreviousData,
    refetchInterval: (q) => (q.state.data?.classification?.status === 'PENDING' ? 4000 : false) });
  const steps = useQuery({ queryKey: [...key, 'steps'], queryFn: () => api<StepResult[]>(`/test-results/${c.resultId}/steps`), placeholderData: keepPreviousData });
  const error = result.error ?? steps.error;
  if (error) return <Failure error={error} retry={() => void Promise.all([result.refetch(), steps.refetch()])} />;
  if (!result.data || !steps.data) return <Loading />;
  const numbers = [...new Set([...result.data.attempts.map((a) => a.attempt), ...steps.data.map((s) => s.attempt)])].sort((a, b) => a - b);
  return (
    <>
      <p className="small">
        <Link to={`/test-cases/${c.testCaseId}`}>{c.displayKey}</Link>, version {c.versionNumber}
      </p>
      {numbers.length === 0 && <p>{going(run) ? 'Not started yet.' : 'This test was not run.'}</p>}
      {numbers.map((n) => (
        <Attempt key={n} n={n} test={c} attempt={result.data.attempts.find((a) => a.attempt === n)} steps={steps.data.filter((s) => s.attempt === n)} />
      ))}
      {!going(run) && ['FAILED', 'ERROR', 'TIMED_OUT'].includes(c.status) && (
        <>
          <Suggestion of={c} classification={result.data.classification} reload={() => result.refetch()} may={canWrite(me.role)} />
          <NextSteps of={c} result={result.data} may={canWrite(me.role)} />
        </>
      )}
    </>
  );
}

const RIGHT = 'In our tests with new kinds of faults, only about half of the suggestions were right.';

function Suggestion({ of, classification: k, reload, may }: { of: TestRunCase; classification: Classification | null; reload: () => Promise<unknown>; may: boolean }) {
  const { form, problem, busy, submit } = useForm(() => api(`/test-results/${of.resultId}/classification`, 'POST'), () => void reload());
  const f = k?.flakiness;
  return (
    <section className="attempt" aria-label={`Suggested cause of ${of.displayKey}`}>
      <h3>Suggested cause</h3>
      <p role="status">
        {!k ? (
          'This failure was not classified.'
        ) : k.status === 'PENDING' ? (
          'Being worked out. The result above does not depend on it.'
        ) : k.status === 'FAILED' ? (
          'No suggestion arrived in time. The result above is not affected.'
        ) : (
          <>
            <Badge value={k.category!} />{' '}
            {k.category === 'UNKNOWN'
              ? k.reason === 'UNSUPPORTED_ERROR'
                ? 'The model does not know this kind of error.'
                : 'The evidence is not clear enough for a suggestion.'
              : `Model score ${k.score!.toFixed(2)}, which is not a probability. ${RIGHT} Check the evidence.`}
          </>
        )}
      </p>
      {f && (
        <p>
          <strong>{f.flaky ? 'Flaky test' : f.status === 'CALCULATED' ? 'Not flaky' : 'Flaky or not: too little history'}</strong>
          {f.status === 'CALCULATED'
            ? `: ${f.passes ?? '–'} passed and ${f.failures ?? '–'} failed in the latest ${f.comparableRuns} comparable runs.`
            : `: ${f.comparableRuns} comparable ${f.comparableRuns === 1 ? 'run' : 'runs'}, at least 5 are needed.`}{' '}
          <span className="small">Comparable means the same test version, application build, environment settings and browser.</span>
        </p>
      )}
      {k?.status === 'COMPLETED' && (
        <details>
          <summary>What the model was given</summary>
          <ul>
            {k.signals.map((s) => (
              <li key={s}>{s}</li>
            ))}
          </ul>
          <p className="small">
            Try {k.attempt}, model {k.modelVersion}
          </p>
        </details>
      )}
      {may && (!k || k.status === 'FAILED') && (
        <form ref={form} onSubmit={(e) => void submit(e)}>
          <Problem problem={problem} />
          <button aria-disabled={busy || undefined}>{k ? 'Ask again' : 'Ask for a suggestion'}</button>
        </form>
      )}
    </section>
  );
}

function NextSteps({ of, result, may }: { of: TestRunCase; result: TestResult; may: boolean }) {
  const navigate = useNavigate();
  const client = useQueryClient();
  const { form, problem, busy, submit } = useForm(
    () => api<Investigation>(`/test-results/${of.resultId}/investigation`, 'POST'),
    ({ id }) => {
      for (const key of ['investigations', 'test-runs']) void client.invalidateQueries({ queryKey: [key] });
      void navigate(`/investigations/${id}`);
    },
  );
  const links = [...result.investigations.map((f) => ({ ...f, to: `/investigations/${f.id}` })), ...result.bugs.map((f) => ({ ...f, to: `/bugs/${f.id}` }))];
  const open = result.investigations.some((i) => i.status !== 'REVIEWED' && i.status !== 'DISMISSED');
  return (
    <section className="attempt" aria-label={`Follow-up of ${of.displayKey}`}>
      <h3>Follow-up</h3>
      {links.length > 0 && (
        <ul>
          {links.map((f) => (
            <li key={f.id}>
              <Link to={f.to}>{f.displayKey}</Link> <Badge value={f.status} />
            </li>
          ))}
        </ul>
      )}
      {may && (
        <form ref={form} onSubmit={(e) => void submit(e)}>
          <Problem problem={problem} />
          {!open && <p className="small">The AI gets a short, cleaned list of what was recorded. It cannot open pages, run tests or change anything.</p>}
          <div className="actions">
            <Button to={`/bugs/new?resultId=${of.resultId}`}>Report a bug</Button>
            {!open && (
              <button className="primary" aria-disabled={busy || undefined}>
                Investigate with AI
              </button>
            )}
          </div>
        </form>
      )}
      {!may && links.length === 0 && <p>Nobody has looked into this failure yet.</p>}
    </section>
  );
}

function Attempt({ n, test, attempt, steps }: { n: number; test: TestRunCase; attempt?: TestAttempt; steps: StepResult[] }) {
  const time = useTime();
  return (
    <section className="attempt" aria-label={`Try ${n} of ${test.displayKey}`}>
      <h3>
        Try {n} {attempt && <Badge value={attempt.status} />}{' '}
        <span className="small">{attempt && `${time(attempt.startedAt)}${attempt.durationMs === null ? '' : `, ${lasted(attempt.durationMs)}`}`}</span>
      </h3>
      {attempt?.errorMessage && (
        <p className="wrap">
          <strong>Observed:</strong> {attempt.errorMessage}
        </p>
      )}
      {steps.length > 0 && (
        <Table caption={`Steps of try ${n}, ${test.displayKey}`} head={['Step', 'Action', 'Element', 'Expected', 'Observed', 'Time', 'Status']}>
          {steps.map((s) => (
            <tr key={s.stepKey}>
              <td>{s.stepKey}</td>
              <td>{actionName(s.action)}</td>
              <td className="wrap">{s.locator ?? '–'}</td>
              <td className="wrap">{s.expected ?? '–'}</td>
              <td className="wrap">
                {s.actual ?? '–'}
                {s.errorMessage && <div className="small">{s.errorMessage}</div>}
              </td>
              <td className="nowrap">{lasted(s.durationMs)}</td>
              <td>
                <Badge value={s.status} />
              </td>
            </tr>
          ))}
        </Table>
      )}
      {attempt && <Evidence artifacts={attempt.artifacts} test={test} />}
    </section>
  );
}

const size = (bytes: number | null) => (bytes === null ? '' : bytes < 1024 ? `${bytes} bytes` : bytes < 1024 ** 2 ? `${Math.ceil(bytes / 1024)} KB` : `${(bytes / 1024 ** 2).toFixed(1)} MB`);

function Evidence({ artifacts, test }: { artifacts: Artifact[]; test: TestRunCase }) {
  const name = (a: Artifact) => `${label(a.type)}${a.stepKey ? ` at ${a.stepKey}` : ''}`;
  const url = (a: Artifact) => `/api/v1/artifacts/${a.id}/download`;
  const stored = artifacts.filter((a) => a.state === 'STORED');
  const pictures = stored.filter((a) => a.type === 'SCREENSHOT');
  return (
    <>
      <h4 className="small">Evidence</h4>
      {artifacts.length === 0 && <p>None recorded.</p>}
      {pictures.length > 0 && (
        <ul className="shots">
          {pictures.map((a) => (
            <li key={a.id}>
              <a href={url(a)} download={a.fileName}>
                <img src={url(a)} alt="" loading="lazy" />
                {name(a)}
                <span className="hidden"> of {test.displayKey}, download</span>
              </a>
            </li>
          ))}
        </ul>
      )}
      <ul>
        {stored
          .filter((a) => a.type !== 'SCREENSHOT')
          .map((a) => (
            <li key={a.id}>
              <a href={url(a)} download={a.fileName}>
                {name(a)}
              </a>{' '}
              <span className="small">{size(a.sizeBytes)}</span>
            </li>
          ))}
        {artifacts
          .filter((a) => a.state !== 'STORED')
          .map((a) => (
            <li key={a.id}>
              {name(a)}: <span className="small">{why(a.reasonCode)}</span>
            </li>
          ))}
      </ul>
    </>
  );
}

function Report({ run }: { run: TestRunDetail }) {
  const time = useTime();
  const [problem, setProblem] = useState('');
  const save = async () => {
    setProblem('');
    try {
      const r = run.summary;
      const lines = [
        `Test run ${r.displayKey}: ${label(r.status)}`,
        ...(r.errorCode ? [why(r.errorCode)] : []),
        `${r.project.name}, ${label(r.environment.name)}, build ${run.buildLabel ?? 'not reported'}`,
        `Started by ${r.startedBy.displayName}, ${time(r.queuedAt)}. Duration ${lasted(r.durationMs)}.`,
        `${r.counts.total} tests: ${r.counts.passed} passed, ${r.counts.failed} failed, ${r.counts.error} error, ${r.counts.timedOut} timed out, ${r.counts.skipped} skipped, ${r.counts.cancelled} cancelled`,
        ...(run.runNote ? [`Note: ${run.runNote}`] : []),
      ];
      for (const c of run.cases) {
        lines.push('', `${c.displayKey}: ${c.title} (version ${c.versionNumber})`, `${label(c.status)}${c.passedOnRetry ? ' on a retry' : ''}, ${c.attempts} tries, ${lasted(c.durationMs)}`);
        if (c.attempts === 0) continue;
        const steps = await api<StepResult[]>(`/test-results/${c.resultId}/steps`);
        for (const s of steps) {
          lines.push(`  Try ${s.attempt}, ${s.stepKey} ${label(s.status)}: ${actionName(s.action)}${s.locator ? ` ${s.locator}` : ''}. ${s.expected ?? ''}${s.actual ? ` | Observed: ${s.actual}` : ''}${s.errorMessage ? ` | ${s.errorMessage}` : ''}`);
        }
      }
      const link = document.createElement('a');
      link.href = URL.createObjectURL(new Blob([lines.join('\n') + '\n'], { type: 'text/plain' }));
      link.download = `${r.displayKey}.txt`;
      link.click();
      setTimeout(() => URL.revokeObjectURL(link.href), 10_000);
    } catch (e) {
      setProblem((e as Error).message);
    }
  };
  return (
    <>
      <button type="button" onClick={() => void save()}>
        Export report
      </button>
      {problem && <span role="alert">{problem}</span>}
    </>
  );
}
