import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router';
import { api, type Paged, type Project, type TestCase, type TestCaseRow, type TestCaseVersion, type TestPlan, type TestStep } from '../api';
import { canTest, canWrite, useSession, useTime } from '../session';
import { Badge, Button, Choice, Confirm, Failure, Field, found, Header, label, length, Loading, Pages, Problem, Search, Table, useFilters, useForm } from '../ui';
import { Activity } from './Activity';
import { actionName, way } from './ApplicationMap';
import { Simulated } from './Generation';

export const TYPES = ['FUNCTIONAL', 'NEGATIVE', 'EDGE', 'VALIDATION', 'REGRESSION', 'EXPLORATORY'] as const;
export const PRIORITIES = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW'] as const;
const STATUSES = ['NEEDS_REVIEW', 'NEEDS_INPUT', 'DRAFT', 'APPROVED', 'REJECTED', 'ARCHIVED'];
const named = (values: readonly string[]): [string, string][] => values.map((v) => [v, label(v)]);

const refresh = (client: ReturnType<typeof useQueryClient>) =>
  Promise.all(['test-cases', 'coverage', 'requirements', 'projects', 'audit'].map((key) => client.invalidateQueries({ queryKey: [key] })));

export function TestCases() {
  const { me } = useSession();
  const time = useTime();
  const client = useQueryClient();
  const filters = useFilters(['q', 'projectId', 'status', 'priority', 'testType']);
  const [chosen, setChosen] = useState<string[]>([]);
  const projects = useQuery({ queryKey: ['projects', 'options', ''], queryFn: () => api<Paged<Project>>('/projects?size=100&sort=name') });
  const { data, error, refetch } = useQuery({
    queryKey: ['test-cases', 'list', filters.query],
    queryFn: () => api<Paged<TestCaseRow>>(`/test-cases?${filters.query}`),
    placeholderData: keepPreviousData,
  });
  const picked = data?.items.filter((t) => chosen.includes(t.id) && t.status === 'NEEDS_REVIEW') ?? [];
  const review = canTest(me.role);
  return (
    <>
      <Header title="Test cases" lead="Proposed and written tests. Only approved versions can be run.">
        {review && (
          <Button to="/test-cases/new" primary>
            Write a test
          </Button>
        )}
      </Header>
      <div className="filters">
        <Search filters={filters} text="Search ID, title or requirement" />
        <Choice filters={filters} name="projectId" text="Project" options={projects.data?.items.map((p) => [p.id, p.name]) ?? []} />
        <Choice filters={filters} name="status" text="Status" options={named(STATUSES)} />
        <Choice filters={filters} name="priority" text="Priority" options={named(PRIORITIES)} />
        <Choice filters={filters} name="testType" text="Type" options={named(TYPES)} />
      </div>
      {error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data ? (
        <Loading />
      ) : data.items.length === 0 ? (
        <section className="card empty">
          <h2>{filters.active ? 'No matching test cases' : 'No test cases yet'}</h2>
          <p>{filters.active ? 'Try a different search or filter.' : 'Open a requirement that is ready, then generate tests for it.'}</p>
          {filters.active && (
            <button type="button" onClick={filters.clear}>
              Clear filters
            </button>
          )}
        </section>
      ) : (
        <>
          {picked.length > 0 && (
            <Confirm
              action={`Approve ${picked.length} selected`}
              title={`Approve ${picked.length} ${picked.length === 1 ? 'test' : 'tests'}?`}
              run={async () => {
                await api('/test-cases/bulk-approve', 'POST', { items: picked.map((t) => ({ testCaseId: t.id, versionId: t.versionId, version: t.version })) });
                setChosen([]);
                await refresh(client);
              }}
            >
              <p>You confirm that you have read these tests. If one cannot be approved, none is.</p>
              <ul>
                {picked.map((t) => (
                  <li key={t.id}>
                    {t.displayKey}: {t.title}
                  </li>
                ))}
              </ul>
            </Confirm>
          )}
          <Table caption="Test cases" head={[...(review ? ['Select'] : []), 'ID', 'Title', 'Requirement', 'Type', 'Priority', 'Status', 'Updated']}>
            {data.items.map((t) => (
              <tr key={t.id}>
                {review && (
                  <td>
                    {t.status === 'NEEDS_REVIEW' && (
                      <input
                        type="checkbox"
                        aria-label={`Select ${t.displayKey}`}
                        checked={chosen.includes(t.id)}
                        onChange={(e) => setChosen(e.target.checked ? [...chosen, t.id] : chosen.filter((c) => c !== t.id))}
                      />
                    )}
                  </td>
                )}
                <td className="nowrap">{t.displayKey}</td>
                <th scope="row">
                  <Link to={`/test-cases/${t.id}`}>{t.title}</Link> {t.simulated && <Simulated />}
                </th>
                <td className="nowrap">{t.requirement ? <Link to={`/requirements/${t.requirement.id}`}>{t.requirement.displayKey}</Link> : 'None'}</td>
                <td>{label(t.testType)}</td>
                <td>
                  <Badge value={t.priority} />
                </td>
                <td>
                  <Badge value={t.status} />
                </td>
                <td>{time(t.updatedAt)}</td>
              </tr>
            ))}
          </Table>
          <Pages of="test cases" data={data} go={(page) => filters.set('page', page ? String(page) : '')} />
        </>
      )}
    </>
  );
}

const Step = ({ s }: { s: TestStep }) => (
  <li className="wrap">
    {actionName(s.action)} {s.locator ? way(s.locator) : (s.relativePath ?? s.expectedPath ?? (s.label !== undefined ? `“${s.label}”` : ''))}
    {s.unresolved && <span className="unresolved">Element missing: {s.unresolved}</span>}
    {(s.valueRef ?? s.expectedValueRef) && ` ${s.valueRef ? 'with the value of' : 'to be the value of'} ${s.valueRef ?? s.expectedValueRef}`}
    {s.literal !== undefined && ` with “${s.literal}”`}
    {s.option && `: “${s.option.value}”`}
    {s.expectedText !== undefined && `: ${s.matchMode === 'CONTAINS' ? 'contains' : 'exactly'} “${s.expectedText}”`}
    {s.expectedValue !== undefined && `: “${s.expectedValue}”`}
    {s.expectedCount !== undefined && `: ${s.expectedCount}`}
    {s.criterionId && <span className="small"> proves {s.criterionId}</span>}
  </li>
);

function Plan({ plan }: { plan: TestPlan }) {
  return (
    <>
      <p className="story">{plan.objective}</p>
      {plan.preconditions.length > 0 && (
        <>
          <h3>Before it starts</h3>
          <ul>
            {plan.preconditions.map((p, i) => (
              <li key={i}>{p}</li>
            ))}
          </ul>
        </>
      )}
      <h3>Steps</h3>
      <ol>
        {plan.steps.map((s) => (
          <Step key={s.stepKey} s={s} />
        ))}
      </ol>
      <h3>Expected results</h3>
      <ol>
        {plan.expectedAssertions.map((s) => (
          <Step key={s.stepKey} s={s} />
        ))}
      </ol>
    </>
  );
}

export const place = (at: string) =>
  at.replace(/^steps\[(\d+)\].*/, (_, n) => `Step ${Number(n) + 1}`).replace(/^expectedAssertions\[(\d+)\].*/, (_, n) => `Expected result ${Number(n) + 1}`);

function Reject({ test }: { test: TestCaseRow }) {
  const client = useQueryClient();
  const [reason, setReason] = useState('');
  const [open, setOpen] = useState(false);
  const { form, errors, problem, busy, submit } = useForm(
    () => api(`/test-cases/${test.id}/versions/${test.versionId}/reject`, 'POST', { version: test.version, reason }),
    () => void refresh(client),
  );
  return (
    <details open={open} onToggle={(e) => setOpen(e.currentTarget.open)}>
      <summary>Reject this version</summary>
      <form ref={form} noValidate onSubmit={(e) => void submit(e, found({ reason: length(reason, 10, 500) }))}>
        <Problem problem={problem} errors={errors} shown={['reason']} />
        <Field label="Reason" name="reason" errors={errors} required hint="10 to 500 characters. The next author reads it.">
          {(p) => <textarea {...p} rows={2} maxLength={500} value={reason} onChange={(e) => setReason(e.target.value)} />}
        </Field>
        <button className="danger" aria-disabled={busy || undefined}>
          Reject
        </button>
      </form>
    </details>
  );
}

function History({ id, current }: { id: string; current: number }) {
  const time = useTime();
  const { data, error, refetch } = useQuery({ queryKey: ['test-cases', id, 'versions', current], queryFn: () => api<TestCaseVersion[]>(`/test-cases/${id}/versions`) });
  return (
    <section className="card pad">
      <h2>Versions</h2>
      {error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data ? (
        <Loading />
      ) : (
        data.map((v) => (
          <details key={v.id}>
            <summary>
              Version {v.versionNumber}: {v.plan.title} <Badge value={v.status} />{' '}
              <span className="small">
                {v.createdBy}, {time(v.createdAt)}
              </span>
            </summary>
            {v.reviewedAt && (
              <p className="small">
                {label(v.status)} by {v.reviewedBy} {time(v.reviewedAt)}
                {v.reason && `: ${v.reason}`}
              </p>
            )}
            <Plan plan={v.plan} />
          </details>
        ))
      )}
    </section>
  );
}

export function TestCaseDetail() {
  const { id } = useParams();
  const { me } = useSession();
  const time = useTime();
  const client = useQueryClient();
  const { data, error, refetch } = useQuery({ queryKey: ['test-cases', id], queryFn: () => api<TestCase>(`/test-cases/${id}`) });
  if (error) return <Failure error={error} retry={() => void refetch()} />;
  if (!data) return <Loading />;
  const { summary: t, current: v, problems, criteria } = data;
  const editable = canTest(me.role) && t.project.status !== 'ARCHIVED' && t.status !== 'ARCHIVED';
  const waiting = t.status === 'NEEDS_REVIEW' || t.status === 'NEEDS_INPUT';
  const blocked = problems.length > 0 || v.questions.length > 0;
  return (
    <>
      <Header title={t.title} lead={t.displayKey}>
        {t.status === 'APPROVED' && canWrite(me.role) && t.project.status !== 'ARCHIVED' && (
          <Button to={`/executions/new?projectId=${t.project.id}&environmentId=${v.environmentId}&test=${t.versionId}`}>Run</Button>
        )}
        {t.status !== 'ARCHIVED' && <Button to={`/regression?testCaseId=${t.id}`}>Related tests</Button>}
        {editable && (
          <>
            <Button to={`/test-cases/${t.id}/edit`}>Edit</Button>
            <Confirm danger action="Archive" title={`Archive ${t.displayKey}?`} run={() => api(`/test-cases/${t.id}/archive`, 'POST', { version: t.version }).then(() => refresh(client))}>
              <p>It leaves the list and can no longer be run or edited. Its versions are kept.</p>
            </Confirm>
            {t.status === 'NEEDS_REVIEW' && !blocked && (
              <Confirm
                action="Approve"
                title={`Approve version ${t.versionNumber}?`}
                run={() => api(`/test-cases/${t.id}/versions/${t.versionId}/approve`, 'POST', { version: t.version }).then(() => refresh(client))}
              >
                <p>You confirm that these steps and expected results are right. This version can then be run and never changes again.</p>
              </Confirm>
            )}
          </>
        )}
      </Header>
      {t.simulated && (
        <p className="notice">
          <Simulated /> Fixed rules made the first version of this test. No AI wrote it.
        </p>
      )}
      {waiting && blocked && (
        <section className="notice" aria-label="To settle before approval">
          <p>
            <strong>This test cannot be approved yet.</strong> {canTest(me.role) && 'Edit it and settle these points:'}
          </p>
          <ul>
            {problems.map((p, i) => (
              <li key={i}>
                {place(p.at)}: {p.message}
              </li>
            ))}
            {v.questions.map((q, i) => (
              <li key={`q${i}`}>Question: {q}</li>
            ))}
          </ul>
        </section>
      )}
      {v.status === 'REJECTED' && v.reason && <p className="notice">Rejected by {v.reviewedBy}: {v.reason}</p>}
      <section className="card pad">
        <h2>Test</h2>
        <dl>
          <dt>Status</dt>
          <dd>
            <Badge value={t.status} />
          </dd>
          <dt>Version</dt>
          <dd>{t.versionNumber}</dd>
          <dt>Project</dt>
          <dd>
            <Link to={`/projects/${t.project.id}`}>{t.project.name}</Link>
          </dd>
          <dt>Requirement</dt>
          <dd>
            {t.requirement ? (
              <>
                <Link to={`/requirements/${t.requirement.id}`}>
                  {t.requirement.displayKey}: {t.requirement.title}
                </Link>{' '}
                <span className="small">revision {t.requirement.revision}</span>
              </>
            ) : (
              'None'
            )}
          </dd>
          <dt>Type</dt>
          <dd>{label(t.testType)}</dd>
          <dt>Priority</dt>
          <dd>
            <Badge value={t.priority} />
          </dd>
          <dt>Source</dt>
          <dd>{t.simulated ? 'Simulated' : t.source === 'AI' ? 'AI' : 'Written by hand'}</dd>
          <dt>Last change</dt>
          <dd>
            {v.createdBy}, {time(v.createdAt)}
          </dd>
          {v.reviewedAt && (
            <>
              <dt>{label(v.status)}</dt>
              <dd>
                {v.reviewedBy}, {time(v.reviewedAt)}
              </dd>
            </>
          )}
        </dl>
        {t.requirement && t.requirement.revision !== t.requirement.currentRevision && (
          <p className="notice">The requirement has a newer revision ({t.requirement.currentRevision}). Edit this test to bring it up to date.</p>
        )}
        {v.plan.criterionIds.length > 0 && (
          <>
            <h3>Proves</h3>
            <ul className="criteria-list">
              {criteria
                .filter((c) => v.plan.criterionIds.includes(c.key))
                .map((c) => (
                  <li key={c.key}>
                    <strong>{c.key}</strong> {c.description}
                  </li>
                ))}
            </ul>
          </>
        )}
        <Plan plan={v.plan} />
        {editable && waiting && <Reject key={t.version} test={t} />}
      </section>
      <History id={t.id} current={t.version} />
      <Activity filter={`entityId=${t.id}`} />
    </>
  );
}
