import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useState, type KeyboardEvent, type ReactNode } from 'react';
import { Link } from 'react-router';
import { api, type CategoryCount, type Dashboard, type Paged, type Project } from '../api';
import { canManage, canWrite, useSession, useTime } from '../session';
import { Badge, Button, Choice, Failure, Header, label, Loading, Table, useFilters } from '../ui';

const FILTERS = ['projectId', 'environment', 'from', 'to'];
const rate = (value: number | null) => (value === null ? '–' : `${value.toFixed(1)}%`);
const some = (count: number, one: string, more = `${one}s`) => `${count} ${count === 1 ? one : more}`;

export function Overview() {
  const { me } = useSession();
  const time = useTime();
  const filters = useFilters(FILTERS);
  const projects = useQuery({ queryKey: ['projects', 'options', ''], queryFn: () => api<Paged<Project>>('/projects?size=100&sort=name') });
  const { data: d, error, refetch } = useQuery({
    queryKey: ['dashboard', filters.query],
    queryFn: () => api<Dashboard>(`/dashboard/summary?${filters.query}`),
    placeholderData: keepPreviousData,
    refetchInterval: 30_000,
  });
  const list = (path: string, can: string[], more: Record<string, string> = {}) => {
    const used = FILTERS.filter((f) => filters.get(f));
    if (used.some((f) => !can.includes(f))) return undefined;
    return `${path}?${new URLSearchParams({ ...Object.fromEntries(used.map((f) => [f, filters.get(f)])), ...more })}`;
  };
  return (
    <>
      <Header title="Overview" lead="Counted from the records of this workspace.">
        {canWrite(me.role) && (
          <>
            <Button to="/requirements/new">New requirement</Button>
            <Button to="/regression">Regression tests</Button>
            <Button to="/executions/new" primary>
              New test run
            </Button>
          </>
        )}
      </Header>
      <div className="filters">
        <Choice filters={filters} name="projectId" text="Project" options={projects.data?.items.map((p) => [p.id, p.name]) ?? []} />
        <Choice filters={filters} name="environment" text="Environment" options={['DEVELOPMENT', 'QA', 'STAGING'].map((e) => [e, label(e)])} />
        {(['from', 'to'] as const).map((name) => (
          <label key={name} className="choice">
            {name === 'from' ? 'From' : 'To'}
            <input type="date" value={filters.get(name)} onChange={(e) => filters.set(name, e.target.value)} />
          </label>
        ))}
        {filters.active && (
          <button type="button" onClick={filters.clear}>
            Clear filters
          </button>
        )}
      </div>
      {error && <Failure error={error} retry={() => void refetch()} />}
      {!d ? (
        !error && <Loading />
      ) : d.projects.total === 0 && !filters.active ? (
        <Start manage={canManage(me.role)} />
      ) : (
        <>
          <ul className="metrics" aria-label="Key numbers">
            <Tile name="Requirements" value={d.requirements.total} to={list('/requirements', ['projectId'])}>
              {d.requirements.withApprovedTest} with an approved test
            </Tile>
            <Tile name="Approved tests" value={d.testCases.approved} to={list('/test-cases', ['projectId'], { status: 'APPROVED' })}>
              of {d.testCases.total}, {d.testCases.toReview} to review
            </Tile>
            <Tile name="Test runs" value={d.runs.counts.total} to={list('/executions', FILTERS)}>
              {d.runs.counts.passed} passed, {d.runs.counts.failed} failed, {d.runs.counts.total - d.runs.counts.passed - d.runs.counts.failed} other
            </Tile>
            <Tile name="Pass rate of tests" value={rate(d.results.passRate)}>
              {d.results.passRate === null
                ? 'No test has passed or failed yet'
                : `${d.results.counts.passed} of ${d.results.counts.passed + d.results.counts.failed + d.results.counts.timedOut}${d.results.counts.passedOnRetry ? `, ${d.results.counts.passedOnRetry} only on a retry` : ''}`}
            </Tile>
            <Tile name="Open bugs" value={d.bugs.open} to={list('/bugs', ['projectId', 'from', 'to'], { status: 'OPEN' })}>
              {d.bugs.inProgress} in progress, {some(d.bugs.fixNotVerified, 'fix', 'fixes')} to verify
            </Tile>
            <Tile name="Investigations to review" value={d.investigationsToReview} to={list('/investigations', ['projectId'], { status: 'READY_FOR_REVIEW' })}>
              proposed by the AI, decided by people
            </Tile>
          </ul>
          <Trend days={d.trend} />
          <div className="halves">
            <section className="card pad">
              <h2>Why tests did not pass</h2>
              {d.failures.total === 0 ? (
                <p>No test has failed in this selection.</p>
              ) : (
                <>
                  <p className="small">Suggested by the classification model for {some(d.failures.total, 'result')}. A suggestion can be wrong.</p>
                  <Bars of="Suggested causes" items={[...d.failures.categories, ...(d.failures.notClassified ? [{ category: 'Not classified', count: d.failures.notClassified }] : [])]} total={d.failures.total} />
                </>
              )}
              {d.confirmedCauses.length > 0 && (
                <>
                  <h3>Confirmed by a person</h3>
                  <Bars of="Confirmed causes" items={d.confirmedCauses} total={d.confirmedCauses.reduce((n, c) => n + c.count, 0)} />
                </>
              )}
            </section>
            <section className="card pad">
              <h2>Flaky tests</h2>
              {d.flaky.total === 0 ? (
                <p>None found. A test counts as flaky when it both passed and failed under the same conditions, in at least five comparable runs.</p>
              ) : (
                <>
                  <p className="small">Passed and failed in their latest comparable runs, at most ten. A new build starts the count again.</p>
                  <ul className="activity">
                    {d.flaky.tests.map((t) => (
                      <li key={t.testCaseId}>
                        <Link to={`/test-cases/${t.testCaseId}`}>{t.displayKey}</Link> {t.title}
                        <div className="small">
                          {t.passes} passed and {t.failures} failed in {t.comparableRuns} comparable runs
                        </div>
                      </li>
                    ))}
                  </ul>
                  {d.flaky.total > d.flaky.tests.length && <p className="small">And {d.flaky.total - d.flaky.tests.length} more.</p>}
                </>
              )}
            </section>
          </div>
          <h2 className="part">Environments</h2>
          {d.health.length === 0 ? (
            <section className="card empty">
              <p>No environment matches these filters.</p>
            </section>
          ) : (
            <Table caption="Environments" head={['Project', 'Environment', 'Connection', 'Approved tests', 'Runs', 'Pass rate', 'Last run']}>
              {d.health.map((h) => (
                <tr key={h.environment.id}>
                  <th scope="row">
                    <Link to={`/projects/${h.project.id}`}>{h.project.name}</Link>
                  </th>
                  <td>{label(h.environment.name)}</td>
                  <td>
                    <Badge value={h.environment.status} />
                  </td>
                  <td>{h.approvedTests}</td>
                  <td>{h.runs}</td>
                  <td>
                    {rate(h.passRate)} {h.passRate !== null && <span className="small">of {h.passed + h.failed}</span>}
                  </td>
                  <td>
                    {h.lastRun ? (
                      <>
                        <Link to={`/executions/${h.lastRun.id}`}>{h.lastRun.displayKey}</Link> <Badge value={h.lastRun.status} />
                      </>
                    ) : (
                      'None'
                    )}
                  </td>
                </tr>
              ))}
            </Table>
          )}
          <h2 className="part">Recent runs</h2>
          {d.recentRuns.length === 0 ? (
            <section className="card empty">
              <p>No test run in this selection.</p>
            </section>
          ) : (
            <Table caption="Recent runs" head={['Run', 'Project', 'Environment', 'Passed', 'Status', 'Started by', 'Started']}>
              {d.recentRuns.map((r) => (
                <tr key={r.id}>
                  <th scope="row">
                    <Link to={`/executions/${r.id}`}>{r.displayKey}</Link>
                    {r.regressionFor && <div className="small">Regression for {r.regressionFor.displayKey}</div>}
                  </th>
                  <td>{r.project.name}</td>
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
          )}
          <p className="small">
            As of {time(d.generatedAt)}. The pass rate leaves out errors, skipped and cancelled tests. Days follow the time zone {d.filter.timezone}.
          </p>
        </>
      )}
    </>
  );
}

function Start({ manage }: { manage: boolean }) {
  return (
    <section className="card empty">
      <h2>Nothing to show yet</h2>
      <p>
        {manage ? 'Register the application you want to test. Then write a requirement, approve its tests and start the first run.' : 'Ask an administrator or QA lead to register a project. Numbers appear here when there is something to count.'}
      </p>
      {manage && (
        <p>
          <Button to="/projects/new" primary>
            Register a project
          </Button>
        </p>
      )}
    </section>
  );
}

const Tile = ({ name, value, to, children }: { name: string; value: ReactNode; to?: string; children: ReactNode }) => (
  <li>
    {to ? <Link to={to}>{name}</Link> : name}
    <strong>{value}</strong>
    <span className="small">{children}</span>
  </li>
);

const Bars = ({ of, items, total }: { of: string; items: (CategoryCount | { category: string; count: number })[]; total: number }) => (
  <ul className="bars" aria-label={of}>
    {items.map((i) => (
      <li key={i.category}>
        <span>{label(i.category)}</span>
        <span className="bar" aria-hidden="true">
          <span style={{ width: `${(100 * i.count) / total}%` }} />
        </span>
        <strong>{i.count}</strong>
      </li>
    ))}
  </ul>
);

const SERIES = [['passed', 'Passed'], ['failed', 'Failed or timed out'], ['error', 'Error']] as const;
type Day = Dashboard['trend'][number];
const sum = (d: Day) => d.passed + d.failed + d.error;
const named = (day: string, style: 'short' | 'long' = 'short') => new Intl.DateTimeFormat(undefined, { day: 'numeric', month: style, timeZone: 'UTC' }).format(new Date(`${day}T00:00:00Z`));

function Trend({ days }: { days: Day[] }) {
  const [at, setAt] = useState<number | null>(null);
  const most = Math.max(...days.map(sum));
  const top = [2, 4, 10, 20, 40, 100, 200, 400, 1000, 2000, 4000, 10_000].find((n) => n >= most) ?? most;
  const move = (e: KeyboardEvent) => {
    const step = { ArrowLeft: -1, ArrowRight: 1 }[e.key];
    if (!step) return;
    e.preventDefault();
    setAt(Math.min(days.length - 1, Math.max(0, (at ?? days.length) + step)));
  };
  const chosen = at === null ? undefined : days[at];
  return (
    <section className="card pad">
      <h2>Test results per day</h2>
      {most === 0 ? (
        <p>
          No test result from {named(days[0]!.day)} to {named(days.at(-1)!.day)}.
        </p>
      ) : (
        <>
          <ul className="legend">
            {SERIES.map(([key, name]) => (
              <li key={key}>
                <span className={`swatch ${key}`} aria-hidden="true" /> {name}
              </li>
            ))}
          </ul>
          <div className="chart" role="group" tabIndex={0} aria-label="Test results per day. Use the left and right arrow keys to read each day." onKeyDown={move} onMouseLeave={() => setAt(null)} onBlur={() => setAt(null)}>
            <div className="scale" aria-hidden="true">
              <span>{top}</span>
              <span>{top / 2}</span>
              <span>0</span>
            </div>
            <div className="columns" aria-hidden="true">
              {days.map((d, n) => (
                <div key={d.day} className={n === at ? 'column on' : 'column'} onMouseEnter={() => setAt(n)}>
                  {[...SERIES].reverse().map(([key]) => d[key] > 0 && <span key={key} className={key} style={{ height: `${(100 * d[key]) / top}%` }} />)}
                </div>
              ))}
            </div>
            {chosen && (
              <div className="tip" style={at! < days.length / 2 ? { left: `calc(44px + ${(100 * at!) / days.length}%)` } : { right: `${(100 * (days.length - at!)) / days.length}%` }}>
                <strong>{named(chosen.day, 'long')}</strong>
                {SERIES.map(([key, name]) => (
                  <div key={key}>
                    <span className={`swatch ${key}`} aria-hidden="true" /> {name}: {chosen[key]}
                  </div>
                ))}
              </div>
            )}
            <div className="axis" aria-hidden="true">
              <span>{named(days[0]!.day)}</span>
              {days.length > 8 && <span>{named(days[Math.floor(days.length / 2)]!.day)}</span>}
              <span>{named(days.at(-1)!.day)}</span>
            </div>
          </div>
          <p className="hidden" role="status">
            {chosen && `${named(chosen.day, 'long')}: ${SERIES.map(([key, name]) => `${chosen[key]} ${name.toLowerCase()}`).join(', ')}`}
          </p>
          <details>
            <summary>Show as a table</summary>
            <Table caption="Test results per day" head={['Day', ...SERIES.map(([, name]) => name)]}>
              {days
                .filter((d) => sum(d) > 0)
                .map((d) => (
                  <tr key={d.day}>
                    <th scope="row">{named(d.day, 'long')}</th>
                    {SERIES.map(([key]) => (
                      <td key={key}>{d[key]}</td>
                    ))}
                  </tr>
                ))}
            </Table>
          </details>
        </>
      )}
    </section>
  );
}
