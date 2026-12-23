import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router';
import { api, type Paged, type Project, type Recommendation, type Recommendations, type SourceType, type TestRunPage } from '../api';
import { canWrite, useSession, useTime } from '../session';
import { Badge, Button, Failure, Field, Header, label, Loading, Problem, Table, useForm } from '../ui';
import { CheckConnection, LastCheck, waiting } from '../worker';
import { sourcePath, useOnce } from './Runs';

const PARAMS: Record<SourceType, string> = { BUG: 'bugId', REQUIREMENT: 'requirementId', TEST_CASE: 'testCaseId' };
const KINDS: [SourceType, string][] = [['BUG', 'Bug report'], ['REQUIREMENT', 'Requirement'], ['TEST_CASE', 'Test case']];

export function Regression() {
  const [params] = useSearchParams();
  const kind = KINDS.map(([k]) => k).find((k) => params.get(PARAMS[k]));
  return (
    <>
      <Header title="Regression" lead="Approved tests that belong to a change, chosen by fixed rules from stored links. No AI takes part.">
        {kind && <Button to="/regression">Choose something else</Button>}
      </Header>
      {kind ? <Suite kind={kind} id={params.get(PARAMS[kind])!} /> : <Source />}
      <RecentRuns />
    </>
  );
}

function Source() {
  const [kind, setKind] = useState<SourceType>('BUG');
  const [text, setText] = useState('');
  const { data, error, refetch } = useQuery({
    queryKey: ['regression', 'sources', kind, text],
    queryFn: () =>
      api<Paged<{ id?: string; displayKey?: string; title: string; status: string }>>(`${sourcePath[kind]}?${new URLSearchParams({ size: '10', ...(text.trim() && { q: text.trim() }) })}`),
    placeholderData: keepPreviousData,
  });
  return (
    <section className="card pad">
      <h2>What has changed?</h2>
      <div className="filters">
        <label className="choice">
          Start from
          <select value={kind} onChange={(e) => setKind(e.target.value as SourceType)}>
            {KINDS.map(([k, name]) => (
              <option key={k} value={k}>
                {name}
              </option>
            ))}
          </select>
        </label>
        <label className="choice grow">
          Find by ID or title
          <input type="search" maxLength={200} value={text} onChange={(e) => setText(e.target.value)} />
        </label>
      </div>
      {error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data ? (
        <Loading />
      ) : data.items.length === 0 ? (
        <p>{text.trim() ? 'Nothing matches.' : kind === 'BUG' ? 'No bug reports yet.' : kind === 'REQUIREMENT' ? 'No requirements yet.' : 'No test cases yet.'}</p>
      ) : (
        <ul className="activity">
          {data.items.map((x) => (
            <li key={x.id}>
              <Link to={`/regression?${PARAMS[kind]}=${x.id}`}>{x.displayKey}</Link> {x.title} <Badge value={x.status} />
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

function Suite({ kind, id }: { kind: SourceType; id: string }) {
  const [params, setParams] = useSearchParams();
  const environmentId = params.get('environmentId');
  const { data, error, refetch } = useQuery({
    queryKey: ['regression', kind, id, environmentId],
    queryFn: () => api<Recommendations>(`/regression/recommendations?${new URLSearchParams({ [PARAMS[kind]]: id, ...(environmentId && { environmentId }) })}`),
  });
  if (error) return <Failure error={error} retry={() => void refetch()} />;
  if (!data) return <Loading />;
  const s = data.source;
  return (
    <section className="card pad">
      <h2>
        <Link to={`${sourcePath[s.type]}/${s.id}`}>{s.displayKey}</Link>: {s.title}
      </h2>
      <p>
        {data.project.name} <Badge value={s.status} />
      </p>
      <label className="choice">
        Environment
        <select value={data.environment.id} onChange={(e) => setParams({ [PARAMS[kind]]: id, environmentId: e.target.value })}>
          {data.environments.map((e) => (
            <option key={e.id} value={e.id}>
              {label(e.name)}
              {e.status === 'DISABLED' && ' (switched off)'}
            </option>
          ))}
        </select>
      </label>
      {data.items.length === 0 ? (
        <p>
          No stored link leads from {s.displayKey} to a test.{' '}
          {data.unrelatedApproved > 0 && `The project has ${data.unrelatedApproved} approved ${data.unrelatedApproved === 1 ? 'test' : 'tests'} without a connection to it. `}
          {kind === 'BUG' ? 'Link bugs to a test or a requirement to get recommendations.' : 'Write and approve tests for it first.'}
        </p>
      ) : (
        <Choose key={`${data.environment.id} ${data.items.map((i) => i.versionId + !i.blocked).join()}`} data={data} />
      )}
    </section>
  );
}

function Choose({ data }: { data: Recommendations }) {
  const { me } = useSession();
  const navigate = useNavigate();
  const client = useQueryClient();
  const once = useOnce();
  const { source: s, environment, items } = data;
  const [chosen, setChosen] = useState(items.filter((i) => i.suggested).map((i) => i.versionId).slice(0, 50));
  const [retries, setRetries] = useState('0');
  const [note, setNote] = useState('');
  const project = useQuery({
    queryKey: ['projects', data.project.id],
    queryFn: () => api<Project>(`/projects/${data.project.id}`),
    refetchInterval: (q) => (q.state.data && waiting(q.state.data.environments) ? 2000 : false),
  });
  const body = { [PARAMS[s.type]]: s.id, environmentId: environment.id, testCaseVersionIds: chosen, retryCount: Number(retries), runNote: note };
  const { form, errors, problem, busy, submit } = useForm(
    () => api<{ runId: string }>('/regression/runs', 'POST', body, once(body)),
    ({ runId }) => {
      for (const key of ['test-runs', 'projects', 'bugs', 'regression', 'dashboard']) void client.invalidateQueries({ queryKey: [key] });
      void navigate(`/executions/${runId}`);
    },
  );
  const target = project.data?.environments.find((e) => e.id === environment.id);
  const check = target?.lastCheck;
  const connected = target?.status === 'ACTIVE' && check?.status === 'SUCCEEDED' && check.environmentVersion === target.configurationVersion;
  const archived = project.data?.status === 'ARCHIVED';
  const unresolved = s.type === 'BUG' && s.status !== 'RESOLVED';
  const may = canWrite(me.role) && !unresolved && !archived;
  const picked = items.filter((i) => chosen.includes(i.versionId));
  const runnable = items.filter((i) => !i.blocked);
  return (
    <form ref={form} noValidate onSubmit={(e) => void submit(e, chosen.length ? {} : { testCaseVersionIds: 'Choose at least one test.' })}>
      {unresolved && canWrite(me.role) && (
        <p className="notice">
          These tests can check a fix as soon as the bug is marked as resolved. <Link to={`/bugs/${s.id}`}>Open {s.displayKey}</Link>
        </p>
      )}
      {archived && <p className="notice">This project is archived, so nothing can be started.</p>}
      {may && target && !connected && (
        <div className="notice">
          <p>
            This environment has to be reached once with its current settings before tests can run. <LastCheck environment={target} />
          </p>
          <CheckConnection environment={target} />
        </div>
      )}
      <fieldset className="plain">
        <legend className="hidden">Recommended tests</legend>
        <ul className="evidence suite">
          {items.map((i) => (
            <Item key={i.versionId} item={i} may={may} checked={chosen.includes(i.versionId)} choose={(on) => setChosen(on ? [...chosen, i.versionId] : chosen.filter((v) => v !== i.versionId))} />
          ))}
        </ul>
      </fieldset>
      {data.unrelatedApproved > 0 && (
        <p className="small">
          {data.unrelatedApproved} other approved {data.unrelatedApproved === 1 ? 'test has' : 'tests have'} no stored link to {s.displayKey}. Any test can still be chosen in a <Link to={`/executions/new?projectId=${data.project.id}`}>normal run</Link>.
        </p>
      )}
      {may && (
        <>
          <p role="status">
            <strong>{chosen.length}</strong> of {runnable.length} runnable {runnable.length === 1 ? 'test' : 'tests'} chosen for {label(environment.name)}
            {picked.length > 0 && `: ${['CRITICAL', 'HIGH', 'MEDIUM', 'LOW'].flatMap((p) => (picked.some((i) => i.priority === p) ? [`${picked.filter((i) => i.priority === p).length} ${label(p).toLowerCase()}`] : [])).join(', ')} priority`}.
          </p>
          {s.type === 'BUG' && items.some((i) => i.reasons[0]!.code === 'LINKED_TEST' && !chosen.includes(i.versionId)) && <p className="notice">Without the test that is linked to the bug, this run cannot verify the fix.</p>}
          {errors.testCaseVersionIds && (
            <p className="problem" role="alert" tabIndex={-1}>
              {errors.testCaseVersionIds}
            </p>
          )}
          <Problem problem={problem} errors={errors} shown={['testCaseVersionIds', 'retryCount', 'runNote']} />
          <div className="step-fields">
            <Field label="Retries" name="retryCount" errors={errors} required hint={s.type === 'BUG' ? 'A test that passes only on a retry does not verify a fix.' : 'The first failure stays visible.'}>
              {(p) => (
                <select {...p} value={retries} onChange={(e) => setRetries(e.target.value)}>
                  {['0', '1', '2'].map((r) => (
                    <option key={r}>{r}</option>
                  ))}
                </select>
              )}
            </Field>
            <Field label="Run note" name="runNote" errors={errors} hint="Up to 500 characters.">
              {(p) => <input {...p} maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />}
            </Field>
          </div>
          <div className="actions">
            <button type="button" onClick={() => setChosen(runnable.map((i) => i.versionId).slice(0, 50))}>
              Choose all runnable
            </button>
            <button className="primary" aria-disabled={busy || undefined}>
              Start regression run
            </button>
          </div>
        </>
      )}
    </form>
  );
}

function Item({ item: i, may, checked, choose }: { item: Recommendation; may: boolean; checked: boolean; choose: (on: boolean) => void }) {
  const time = useTime();
  const { passed, failed, other } = i.stability;
  return (
    <li>
      <input type="checkbox" aria-label={`Choose ${i.displayKey}`} disabled={!may || !!i.blocked} checked={checked} onChange={(e) => choose(e.target.checked)} />
      <div>
        <p>
          <Link to={`/test-cases/${i.testCaseId}`}>{i.displayKey}</Link> <strong>{i.title}</strong> <Badge value={i.priority} /> <span className="small">version {i.versionNumber}</span>
        </p>
        <p>{i.reasons.map((r) => r.text).join(' ')}</p>
        {i.blocked && <p className="unresolved">Cannot run here: {i.blocked.message}</p>}
        {i.warnings.map((w) => (
          <p key={w.code} className="unresolved">
            {w.message}
          </p>
        ))}
        <p className="small">
          {i.lastResult ? (
            <>
              Last result here: {label(i.lastResult.status).toLowerCase()} in <Link to={`/executions/${i.lastResult.runId}`}>{i.lastResult.runKey}</Link>, {time(i.lastResult.at)}. Last {passed + failed + other}: {passed} passed, {failed} failed
              {other > 0 && `, ${other} with an error`}.
            </>
          ) : (
            'Has not run in this environment yet.'
          )}
        </p>
      </div>
    </li>
  );
}

function RecentRuns() {
  const time = useTime();
  const { data, error, refetch } = useQuery({ queryKey: ['test-runs', 'list', 'regression'], queryFn: () => api<TestRunPage>('/test-runs?trigger=REGRESSION&size=10') });
  return (
    <>
      <h2 className="part">Regression runs</h2>
      {error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data ? (
        <Loading />
      ) : data.items.length === 0 ? (
        <section className="card empty">
          <p>No regression run yet.</p>
        </section>
      ) : (
        <>
          <Table caption="Regression runs" head={['Run', 'For', 'Environment', 'Passed', 'Status', 'Started by', 'Started']}>
            {data.items.map((r) => (
              <tr key={r.id}>
                <th scope="row">
                  <Link to={`/executions/${r.id}`}>{r.displayKey}</Link>
                </th>
                <td>{r.regressionFor && <Link to={`${sourcePath[r.regressionFor.type]}/${r.regressionFor.id}`}>{r.regressionFor.displayKey}</Link>}</td>
                <td>{label(r.environment.name)}</td>
                <td>
                  {r.counts.passed} of {r.counts.total}
                </td>
                <td>
                  <Badge value={r.status} />
                </td>
                <td>{r.startedBy.displayName}</td>
                <td className="nowrap">{time(r.queuedAt)}</td>
              </tr>
            ))}
          </Table>
          {data.totalItems > data.items.length && <Link to="/executions?trigger=REGRESSION">All {data.totalItems} regression runs</Link>}
        </>
      )}
    </>
  );
}
