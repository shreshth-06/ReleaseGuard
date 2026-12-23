import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router';
import { api, type BugDetail as Detail, type BugDraft, type BugFile, type BugPage, type BugStatus, type FixCheck, type FixOutcome, type InvestigationDetail, type Paged, type Priority, type Project, type Requirement } from '../api';
import { canWrite, useSession, useTime } from '../session';
import { Badge, Button, Choice, Failure, Field, found, Header, label, length, Loading, NoAccess, Pages, Problem, Search, Table, useFilters, useForm } from '../ui';
import { Activity } from './Activity';

const STATUSES: BugStatus[] = ['OPEN', 'IN_PROGRESS', 'RESOLVED', 'CLOSED'];
const LEVELS: Priority[] = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW'];
const fileName = (f: BugFile) => `${label(f.type)}${f.stepKey ? ` at ${f.stepKey}` : ''}`;

export function Bugs() {
  const { me } = useSession();
  const time = useTime();
  const filters = useFilters(['q', 'projectId', 'status', 'severity', 'priority', 'assigneeId', 'from', 'to']);
  const projects = useQuery({ queryKey: ['projects', 'options', ''], queryFn: () => api<Paged<Project>>('/projects?size=100&sort=name') });
  const { data, error, refetch } = useQuery({ queryKey: ['bugs', 'list', filters.query], queryFn: () => api<BugPage>(`/bugs?${filters.query}`), placeholderData: keepPreviousData });
  return (
    <>
      <Header title="Bug reports" lead="Defects that a person has reported, with their evidence.">
        {canWrite(me.role) && (
          <Button to="/bugs/new" primary>
            New bug report
          </Button>
        )}
      </Header>
      {data && (
        <ul className="metrics" aria-label="Bug reports">
          {([['Open', data.counts.open], ['In progress', data.counts.inProgress], ['Resolved', data.counts.resolved], ['High or critical', data.counts.highOrCritical]] as const).map(([name, count]) => (
            <li key={name}>
              <strong>{count}</strong> {name}
            </li>
          ))}
        </ul>
      )}
      <div className="filters">
        <Search filters={filters} text="Search bug, title, project or test" />
        <Choice filters={filters} name="projectId" text="Project" options={projects.data?.items.map((p) => [p.id, p.name]) ?? []} />
        <Choice filters={filters} name="status" text="Status" options={STATUSES.map((s) => [s, label(s)])} />
        <Choice filters={filters} name="severity" text="Severity" options={LEVELS.map((s) => [s, label(s)])} />
        <Choice filters={filters} name="priority" text="Priority" options={LEVELS.map((s) => [s, label(s)])} />
        <Choice filters={filters} name="assigneeId" text="Assignee" options={data?.people.map((p) => [p.id, p.displayName]) ?? []} />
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
          <h2>{filters.active ? 'No matching bug reports' : 'No bug reports yet'}</h2>
          <p>{filters.active ? 'Try a different search or filter.' : 'Report one from a failed test, or from a reviewed investigation.'}</p>
          {filters.active && (
            <button type="button" onClick={filters.clear}>
              Clear filters
            </button>
          )}
        </section>
      ) : (
        <>
          <Table caption="Bug reports" head={['Bug', 'Title', 'Project', 'Severity', 'Priority', 'Status', 'Assignee', 'Test', 'Updated']}>
            {data.items.map((b) => (
              <tr key={b.id}>
                <th scope="row">
                  <Link to={`/bugs/${b.id}`}>{b.displayKey}</Link>
                </th>
                <td className="wrap">{b.title}</td>
                <td>{b.project.name}</td>
                <td>
                  <Badge value={b.severity} />
                </td>
                <td>
                  <Badge value={b.priority} />
                </td>
                <td>
                  <Badge value={b.status} />
                  {b.fixDecision === 'VERIFIED' && <div className="small">Fix verified</div>}
                </td>
                <td>{b.assignee?.displayName ?? 'Nobody'}</td>
                <td>{b.test?.displayKey ?? '–'}</td>
                <td className="nowrap">{time(b.updatedAt)}</td>
              </tr>
            ))}
          </Table>
          <Pages of="bug reports" data={data} go={(page) => filters.set('page', page ? String(page) : '')} />
        </>
      )}
    </>
  );
}

interface Values {
  title: string;
  severity: string;
  priority: string;
  observed: string;
  expected: string;
  steps: string;
  assigneeId: string;
  evidence: string[];
}
const EMPTY: Values = { title: '', severity: '', priority: '', observed: '', expected: '', steps: '', assigneeId: '', evidence: [] };
const asLines = (steps: string[]) => steps.map((s) => s.replace(/\s*\n\s*/g, ' ')).join('\n');

export function NewBug() {
  const { me } = useSession();
  const [params] = useSearchParams();
  const investigationId = params.get('investigationId');
  const may = canWrite(me.role);
  const investigation = useQuery({ queryKey: ['investigations', investigationId], queryFn: () => api<InvestigationDetail>(`/investigations/${investigationId}`), enabled: may && !!investigationId });
  const resultId = investigationId ? investigation.data?.summary.resultId : params.get('resultId');
  const draft = useQuery({ queryKey: ['bug-draft', resultId], queryFn: () => api<BugDraft>(`/test-results/${resultId}/bug-draft`), enabled: may && !!resultId, staleTime: Infinity });
  if (!may) return <NoAccess />;
  const linked = !!investigationId || !!params.get('resultId');
  const error = investigation.error ?? draft.error;
  if (error) return <Failure error={error} retry={() => void Promise.all([investigation.refetch(), draft.refetch()])} />;
  if (linked && !draft.data) return <Loading />;
  const d = draft.data;
  const ai = investigation.data?.analysis?.draftBug;
  const cited = new Set(investigation.data?.evidence.filter((e) => ai?.evidenceIds.includes(e.id)).map((e) => e.artifactId));
  const start: Values = d
    ? {
        ...EMPTY,
        title: ai?.title ?? d.title,
        observed: ai?.observedBehaviour ?? d.observedBehaviour,
        expected: ai?.expectedBehaviour ?? d.expectedBehaviour,
        steps: asLines(d.reproductionSteps),
        evidence: d.evidence.filter((f) => cited.has(f.id) || f.type === 'SCREENSHOT').map((f) => f.id).slice(0, 20),
      }
    : EMPTY;
  return (
    <>
      <Header title="New bug report" lead={d ? `From ${investigation.data ? `${investigation.data.summary.displayKey}, ` : ''}${d.run.displayKey}${d.test ? `, ${d.test.displayKey}: ${d.test.title}` : ''}` : 'For a defect that no test run has found.'} />
      {ai && (
        <p className="notice">
          The AI {investigation.data!.summary.simulated && '(simulated) '}proposed the title and the two descriptions. The steps come from the recorded run. Check and correct everything: you are the one who reports it.
        </p>
      )}
      <BugForm start={start} linked={linked} files={d?.evidence ?? []} send={investigationId ? { path: `/investigations/${investigationId}/create-bug` } : { path: '/bugs', more: d ? { resultId: d.resultId } : undefined }} cancel={investigationId ? `/investigations/${investigationId}` : d ? `/executions/${d.run.id}` : '/bugs'} />
    </>
  );
}

export function EditBug() {
  const { id = '' } = useParams();
  const { me } = useSession();
  const { data, error, refetch } = useQuery({ queryKey: ['bugs', id], queryFn: () => api<Detail>(`/bugs/${id}`) });
  if (!canWrite(me.role)) return <NoAccess />;
  if (error) return <Failure error={error} retry={() => void refetch()} />;
  if (!data) return <Loading />;
  const b = data.summary;
  return (
    <>
      <Header title={`Edit ${b.displayKey}`} lead={b.title} />
      <BugForm
        key={b.version}
        start={{ title: b.title, severity: b.severity, priority: b.priority, observed: data.observedBehaviour, expected: data.expectedBehaviour ?? '', steps: asLines(data.reproductionSteps), assigneeId: b.assignee?.id ?? '', evidence: [] }}
        linked={!!data.resultId}
        files={[]}
        person={b.assignee}
        send={{ path: `/bugs/${id}`, method: 'PATCH', more: { version: b.version } }}
        cancel={`/bugs/${id}`}
        reload={() => void refetch()}
      />
    </>
  );
}

function BugForm({ start, linked, files, person, send, cancel, reload }: {
  start: Values;
  linked: boolean;
  files: BugFile[];
  person?: Detail['summary']['assignee'];
  send: { path: string; method?: string; more?: object };
  cancel: string;
  reload?: () => void;
}) {
  const navigate = useNavigate();
  const client = useQueryClient();
  const editing = send.method === 'PATCH';
  const [v, setV] = useState(start);
  const [projectId, setProject] = useState('');
  const [requirementId, setRequirement] = useState('');
  const set = (change: Partial<Values>) => setV({ ...v, ...change });
  const free = !linked && !editing;
  const projects = useQuery({ queryKey: ['projects', 'options', ''], queryFn: () => api<Paged<Project>>('/projects?size=100&sort=name'), enabled: free });
  const requirements = useQuery({ queryKey: ['requirements', 'options', projectId], queryFn: () => api<Paged<Requirement>>(`/requirements?size=100&projectId=${projectId}`), enabled: free && !!projectId });
  const people = useQuery({ queryKey: ['bugs', 'people'], queryFn: () => api<BugPage>('/bugs?size=1').then((page) => page.people) });
  const steps = v.steps.split('\n').map((s) => s.trim()).filter(Boolean);
  const { form, errors, problem, busy, submit } = useForm(
    () =>
      api<Detail>(send.path, send.method ?? 'POST', {
        ...send.more,
        ...(free && { projectId, requirementId: requirementId || null }),
        ...(linked && !editing && { evidence: v.evidence }),
        title: v.title,
        severity: v.severity,
        priority: v.priority,
        observedBehaviour: v.observed,
        expectedBehaviour: v.expected.trim() || null,
        reproductionSteps: steps,
        assigneeId: v.assigneeId || null,
      }),
    (made) => {
      for (const key of ['bugs', 'investigations', 'test-runs', 'audit']) void client.invalidateQueries({ queryKey: [key] });
      void navigate(`/bugs/${made.summary.id}`);
    },
  );
  const choices = [...(people.data ?? []), ...(person && !people.data?.some((p) => p.id === person.id) ? [person] : [])];
  return (
    <form
      ref={form}
      className="card narrow"
      noValidate
      onSubmit={(e) =>
        void submit(
          e,
          found({
            projectId: free && !projectId ? 'Choose a project.' : undefined,
            title: length(v.title, 8, 180),
            severity: v.severity ? undefined : 'Choose a severity.',
            priority: v.priority ? undefined : 'Choose a priority.',
            observedBehaviour: length(v.observed, 12, 4000),
            expectedBehaviour: !linked && !v.expected.trim() ? undefined : length(v.expected, 10, 4000),
            reproductionSteps: steps.length === 0 ? 'Give at least one step.' : steps.length > 30 ? 'Give at most 30 steps.' : steps.some((s) => [...s].length > 500) ? 'Use at most 500 characters per step.' : undefined,
          }),
        )
      }
    >
      <Problem problem={problem} errors={errors} shown={['projectId', 'requirementId', 'title', 'severity', 'priority', 'observedBehaviour', 'expectedBehaviour', 'reproductionSteps', 'assigneeId']} reload={reload} />
      {free && (
        <Field label="Project" name="projectId" errors={errors} required>
          {(p) => (
            <select
              {...p}
              value={projectId}
              onChange={(e) => {
                setProject(e.target.value);
                setRequirement('');
              }}
            >
              <option value="">Choose</option>
              {projects.data?.items
                .filter((x) => x.status !== 'ARCHIVED')
                .map((x) => (
                  <option key={x.id} value={x.id}>
                    {x.name}
                  </option>
                ))}
            </select>
          )}
        </Field>
      )}
      {free && projectId && (
        <Field label="Requirement" name="requirementId" errors={errors} hint="Its tests are then recommended when the fix is checked.">
          {(p) => (
            <select {...p} value={requirementId} onChange={(e) => setRequirement(e.target.value)}>
              <option value="">None</option>
              {requirements.data?.items.map((x) => (
                <option key={x.id} value={x.id}>
                  {x.displayKey}: {x.title}
                </option>
              ))}
            </select>
          )}
        </Field>
      )}
      <Field label="Title" name="title" errors={errors} required hint="8 to 180 characters.">
        {(p) => <input {...p} value={v.title} onChange={(e) => set({ title: e.target.value })} />}
      </Field>
      <div className="step-fields">
        {(['severity', 'priority'] as const).map((name) => (
          <Field key={name} label={label(name.toUpperCase())} name={name} errors={errors} required>
            {(p) => (
              <select {...p} value={v[name]} onChange={(e) => set({ [name]: e.target.value })}>
                <option value="">Choose</option>
                {LEVELS.map((l) => (
                  <option key={l} value={l}>
                    {label(l)}
                  </option>
                ))}
              </select>
            )}
          </Field>
        ))}
      </div>
      <Field label="Observed behaviour" name="observedBehaviour" errors={errors} required>
        {(p) => <textarea {...p} rows={4} value={v.observed} onChange={(e) => set({ observed: e.target.value })} />}
      </Field>
      <Field label="Expected behaviour" name="expectedBehaviour" errors={errors} required={linked}>
        {(p) => <textarea {...p} rows={3} value={v.expected} onChange={(e) => set({ expected: e.target.value })} />}
      </Field>
      <Field label="Steps to reproduce" name="reproductionSteps" errors={errors} required hint="One step per line, at most 30.">
        {(p) => <textarea {...p} rows={Math.min(14, Math.max(5, steps.length + 1))} value={v.steps} onChange={(e) => set({ steps: e.target.value })} />}
      </Field>
      <Field label="Assignee" name="assigneeId" errors={errors}>
        {(p) => (
          <select {...p} value={v.assigneeId} onChange={(e) => set({ assigneeId: e.target.value })}>
            <option value="">Nobody</option>
            {choices.map((x) => (
              <option key={x.id} value={x.id}>
                {x.displayName}
              </option>
            ))}
          </select>
        )}
      </Field>
      {files.length > 0 && (
        <fieldset>
          <legend>Evidence from the run</legend>
          {files.map((f) => (
            <label key={f.id} className="tick">
              <input type="checkbox" checked={v.evidence.includes(f.id)} onChange={(e) => set({ evidence: e.target.checked ? [...v.evidence, f.id] : v.evidence.filter((x) => x !== f.id) })} /> {fileName(f)}
            </label>
          ))}
        </fieldset>
      )}
      <div className="actions">
        <Button to={cancel}>Cancel</Button>
        <button className="primary" aria-disabled={busy || undefined}>
          {editing ? 'Save' : 'Report bug'}
        </button>
      </div>
    </form>
  );
}

const NEXT: Record<BugStatus, [BugStatus, boolean][]> = {
  OPEN: [['IN_PROGRESS', false]],
  IN_PROGRESS: [['RESOLVED', true], ['OPEN', false]],
  RESOLVED: [['CLOSED', false], ['OPEN', true]],
  CLOSED: [['OPEN', true]],
};

export function BugDetail() {
  const { id = '' } = useParams();
  const { me } = useSession();
  const time = useTime();
  const client = useQueryClient();
  const { data, error, refetch } = useQuery({ queryKey: ['bugs', id], queryFn: () => api<Detail>(`/bugs/${id}`), refetchInterval: (q) => (q.state.data?.fix.state === 'CHECKING' ? 4000 : false) });
  if (error) return <Failure error={error} retry={() => void refetch()} />;
  if (!data) return <Loading />;
  const b = data.summary;
  const may = canWrite(me.role);
  const changed = () => {
    for (const key of ['bugs', 'audit', 'test-runs', 'regression', 'dashboard']) void client.invalidateQueries({ queryKey: [key] });
  };
  return (
    <>
      <Header title={b.displayKey} lead={b.title}>
        {may && b.status !== 'CLOSED' && <Button to={`/bugs/${id}/edit`}>Edit</Button>}
      </Header>
      <section className="card pad">
        <h2>Report</h2>
        <dl>
          <dt>Status</dt>
          <dd>
            <Badge value={b.status} />
          </dd>
          <dt>Severity</dt>
          <dd>
            <Badge value={b.severity} />
          </dd>
          <dt>Priority</dt>
          <dd>
            <Badge value={b.priority} />
          </dd>
          <dt>Assignee</dt>
          <dd>{b.assignee?.displayName ?? 'Nobody'}</dd>
          <dt>Reported by</dt>
          <dd>
            {b.createdBy}, {time(b.createdAt)}
          </dd>
          <dt>Project</dt>
          <dd>
            <Link to={`/projects/${b.project.id}`}>{b.project.name}</Link>
          </dd>
          {data.place && (
            <>
              <dt>Seen in</dt>
              <dd>
                {label(data.place.environment)}, {label(data.place.browser)}, build {data.place.buildLabel ?? 'not reported'}
              </dd>
            </>
          )}
        </dl>
        <h3>Observed behaviour</h3>
        <p className="story">{data.observedBehaviour}</p>
        <h3>Expected behaviour</h3>
        <p className="story">{data.expectedBehaviour ?? 'Not described.'}</p>
        <h3>Steps to reproduce</h3>
        <ol className="steps">
          {data.reproductionSteps.map((s, n) => (
            <li key={n}>{s}</li>
          ))}
        </ol>
      </section>
      <section className="card pad">
        <h2>Where it comes from</h2>
        {!b.test && !data.run && <p>Reported by hand, without a test run.</p>}
        <dl>
          {data.requirement && (
            <>
              <dt>Requirement</dt>
              <dd>
                <Link to={`/requirements/${data.requirement.id}`}>{data.requirement.displayKey}</Link> {data.requirement.title}
              </dd>
            </>
          )}
          {b.test && (
            <>
              <dt>Test</dt>
              <dd>
                <Link to={`/test-cases/${b.test.id}`}>{b.test.displayKey}</Link> {b.test.title}
                {b.test.versionNumber !== null && `, version ${b.test.versionNumber}`}
              </dd>
            </>
          )}
          {data.run && (
            <>
              <dt>Test run</dt>
              <dd>
                <Link to={`/executions/${data.run.id}`}>{data.run.displayKey}</Link>
              </dd>
            </>
          )}
          {data.investigation && (
            <>
              <dt>Investigation</dt>
              <dd>
                <Link to={`/investigations/${data.investigation.id}`}>{data.investigation.displayKey}</Link>, {data.investigation.causeConfirmed ? 'cause confirmed by a person' : 'cause not confirmed'}
              </dd>
            </>
          )}
        </dl>
        {data.evidence.length > 0 && (
          <>
            <h3>Evidence</h3>
            <ul>
              {data.evidence.map((f) => (
                <li key={f.id}>
                  <a href={`/api/v1/artifacts/${f.id}/download`} download={f.fileName}>
                    {fileName(f)}
                  </a>
                </li>
              ))}
            </ul>
          </>
        )}
      </section>
      <Fix bug={data} may={may} done={changed} />
      <section className="card pad">
        <h2>Progress</h2>
        <ul className="activity">
          {data.history.map((h, n) => (
            <li key={n}>
              <strong>{h.from ? `${label(h.from)} → ${label(h.to)}` : 'Reported'}</strong> by {h.by} <span className="small">{time(h.at)}</span>
              {h.note && <div className="story">{h.note}</div>}
            </li>
          ))}
        </ul>
        {may && <Move key={b.version} bug={data} admin={me.role === 'ADMIN'} done={changed} />}
      </section>
      <section className="card pad">
        <h2>Notes</h2>
        {data.notes.length === 0 && <p>No notes yet.</p>}
        <ul className="activity">
          {data.notes.map((n) => (
            <li key={n.id}>
              <strong>{n.by}</strong> <span className="small">{time(n.at)}</span>
              <div className="story">{n.text}</div>
            </li>
          ))}
        </ul>
        {may && <Note key={data.notes.length} id={id} done={changed} />}
      </section>
      <Activity filter={`entityId=${id}`} />
    </>
  );
}

const FINDINGS: Record<FixCheck['findings'][number], string> = {
  TESTS_FAILED: 'At least one test failed.',
  NOT_COMPLETE: 'Not every test gave a result.',
  PASSED_ON_RETRY: 'A test passed only on a retry.',
  LINKED_TEST_MISSING: 'The test that is linked to this bug did not take part.',
  SAME_BUILD: 'The application reports the same build as when the bug was found. Check that the fix was installed.',
};

function Fix({ bug: { summary: b, fix }, may, done }: { bug: Detail; may: boolean; done: () => void }) {
  const time = useTime();
  const waiting = fix.state === 'DECISION_NEEDED' ? fix.checks.find((c) => c.current) : undefined;
  return (
    <section className="card pad" aria-label="Fix">
      <h2>Fix</h2>
      <p role="status">
        <Badge value={fix.state} />{' '}
        {
          {
            NOT_RESOLVED: 'Mark the bug as resolved when a fix is installed. Then regression tests can check it.',
            NOT_CHECKED: b.status === 'CLOSED' ? 'It was closed without a verified fix.' : 'No regression run has checked this fix.',
            CHECKING: 'A regression run is going on. This page updates by itself.',
            DECISION_NEEDED: 'The run has ended. The results alone do not close or reopen the bug.',
            VERIFIED: 'A person confirmed the fix after a clean regression run.',
            FAILED: 'The last fix did not work, and the bug is open again.',
            UNRESOLVED: 'The last run did not settle whether the fix works.',
          }[fix.state]
        }
      </p>
      {fix.checks.length > 0 && (
        <ul className="activity">
          {fix.checks.map((c) => (
            <li key={c.run.id}>
              <Link to={`/executions/${c.run.id}`}>{c.run.displayKey}</Link> {c.passed} of {c.total} passed, {label(c.environment)}{' '}
              <span className="small">
                started by {c.startedBy}, {time(c.startedAt)}
                {!c.current && ', for an earlier fix'}
              </span>
              {c.findings.map((f) => (
                <div key={f}>{FINDINGS[f]}</div>
              ))}
              {c.decision && (
                <div>
                  <strong>{{ VERIFIED: 'Fix verified', FAILED: 'Fix failed', UNRESOLVED: 'Still unresolved' }[c.decision.outcome]}</strong> by {c.decision.by} <span className="small">{time(c.decision.at)}</span>
                  {c.decision.note && <div className="story">{c.decision.note}</div>}
                </div>
              )}
            </li>
          ))}
        </ul>
      )}
      {may && waiting && <DecideFix key={waiting.run.id} id={b.id} version={b.version} check={waiting} done={done} />}
      <Button to={`/regression?bugId=${b.id}`}>{b.status === 'RESOLVED' ? 'Choose regression tests' : 'Related tests'}</Button>
    </section>
  );
}

function DecideFix({ id, version, check, done }: { id: string; version: number; check: FixCheck; done: () => void }) {
  const [outcome, setOutcome] = useState<FixOutcome | ''>('');
  const [note, setNote] = useState('');
  const { form, errors, problem, busy, submit } = useForm(() => api(`/bugs/${id}/fix-verifications`, 'POST', { version, runId: check.run.id, outcome, note: note.trim() || null }), done);
  return (
    <form
      ref={form}
      noValidate
      onSubmit={(e) => void submit(e, found({ outcome: outcome ? undefined : 'Choose what the results mean.', note: length(note, outcome === 'VERIFIED' || !outcome ? 0 : 10, 900) }))}
    >
      <h3>Your decision about {check.run.displayKey}</h3>
      <Problem problem={problem} errors={errors} shown={['outcome', 'note']} reload={done} />
      <Field label="Decision" name="outcome" errors={errors} required hint={check.evidence === 'PASSED' ? undefined : 'This run cannot verify the fix, because not every test passed at the first try or the linked test is missing.'}>
        {(p) => (
          <select {...p} value={outcome} onChange={(e) => setOutcome(e.target.value as FixOutcome)}>
            <option value="">Choose</option>
            {check.evidence === 'PASSED' && <option value="VERIFIED">The fix works</option>}
            <option value="FAILED">The fix failed: open the bug again</option>
            <option value="UNRESOLVED">Not clear: leave it resolved and check again</option>
          </select>
        )}
      </Field>
      <Field label="Reason for the decision" name="note" errors={errors} required={outcome === 'FAILED' || outcome === 'UNRESOLVED'}>
        {(p) => <textarea {...p} rows={2} value={note} onChange={(e) => setNote(e.target.value)} />}
      </Field>
      <div className="actions">
        <button className="primary" aria-disabled={busy || undefined}>
          Save decision
        </button>
      </div>
    </form>
  );
}

function Move({ bug: { summary: b }, admin, done }: { bug: Detail; admin: boolean; done: () => void }) {
  const early: [BugStatus, boolean][] = admin && (b.status === 'OPEN' || b.status === 'IN_PROGRESS') ? [['CLOSED', true]] : [];
  const next = [...NEXT[b.status], ...early];
  const [status, setStatus] = useState<BugStatus>(next[0]![0]);
  const [note, setNote] = useState('');
  const needed = next.find(([s]) => s === status)![1];
  const unproven = status === 'CLOSED' && b.status === 'RESOLVED' && b.fixDecision !== 'VERIFIED';
  const { form, errors, problem, busy, submit } = useForm(() => api(`/bugs/${b.id}/transitions`, 'POST', { version: b.version, status, note: note.trim() || null }), done);
  return (
    <form ref={form} noValidate onSubmit={(e) => void submit(e, found({ note: length(note, needed ? 10 : 0, 1000) }))}>
      <Problem problem={problem} errors={errors} shown={['note', 'status']} reload={done} />
      <Field label="New status" name="status" errors={errors} required>
        {(p) => (
          <select {...p} value={status} onChange={(e) => setStatus(e.target.value as BugStatus)}>
            {next.map(([s]) => (
              <option key={s} value={s}>
                {label(s)}
                {early.some(([x]) => x === s) ? ' early, as an administrator' : ''}
              </option>
            ))}
          </select>
        )}
      </Field>
      <Field label={needed ? 'Reason' : 'Comment'} name="note" errors={errors} required={needed} hint={needed ? 'At least 10 characters.' : undefined}>
        {(p) => <textarea {...p} rows={2} value={note} onChange={(e) => setNote(e.target.value)} />}
      </Field>
      {unproven && <p className="notice">No regression run has verified this fix. You can close the bug, but its record will show that.</p>}
      <button aria-disabled={busy || undefined}>Change status</button>
    </form>
  );
}

function Note({ id, done }: { id: string; done: () => void }) {
  const [text, setText] = useState('');
  const { form, errors, problem, busy, submit } = useForm(() => api(`/bugs/${id}/notes`, 'POST', { text }), done);
  return (
    <form ref={form} noValidate onSubmit={(e) => void submit(e, found({ text: length(text, 1, 2000) }))}>
      <Problem problem={problem} errors={errors} shown={['text']} />
      <Field label="New note" name="text" errors={errors} required>
        {(p) => <textarea {...p} rows={2} value={text} onChange={(e) => setText(e.target.value)} />}
      </Field>
      <button aria-disabled={busy || undefined}>Add note</button>
    </form>
  );
}
