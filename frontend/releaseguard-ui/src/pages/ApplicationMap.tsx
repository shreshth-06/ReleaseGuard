import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link, useParams } from 'react-router';
import { api, type DiscoveredElement, type Discovery, type Environment, type Journey, type Locator, type Paged, type Project } from '../api';
import { canManage, canWrite, useSession, useTime } from '../session';
import { Badge, Button, Choice, Confirm, Failure, Header, label, Loading, Pages, Search, Table, useFilters } from '../ui';
import { CheckConnection, explain, LastCheck, waiting } from '../worker';

export const pageName = (page: { route: string; stateKey: string }) =>
  page.stateKey === 'anonymous' ? page.route : `${page.route} (${page.stateKey})`;

const WAYS: Record<Locator['strategy'], string> = { ROLE: 'Role', LABEL: 'Label', PLACEHOLDER: 'Placeholder', TEXT: 'Text', TEST_ID: 'Test ID' };
export const way = (l: Locator) => `${WAYS[l.strategy]}: ${l.role ? `${l.role} ` : ''}“${l.value}”`;

const STATUS = {
  VERIFIED: 'Found once',
  AMBIGUOUS: 'Found several times',
  UNVERIFIED: 'No way to find it',
} as const;

export const useEnvironment = () => {
  const { id, environmentId } = useParams();
  const project = useQuery({
    queryKey: ['projects', id],
    queryFn: () => api<Project>(`/projects/${id}`),
    refetchInterval: (q) => (q.state.data && waiting(q.state.data.environments) ? 2000 : false),
  });
  return { ...project, project: project.data, environment: project.data?.environments.find((e) => e.id === environmentId) };
};

export const useDiscoveries = (environmentId?: string) =>
  useQuery({
    queryKey: ['discoveries', environmentId],
    queryFn: () => api<Discovery[]>(`/environments/${environmentId}/discoveries`),
    enabled: !!environmentId,
    refetchInterval: (q) => (q.state.data?.[0]?.summary.status === 'PENDING' ? 2000 : false),
  });
export const usable = (list?: Discovery[]) => list?.find((d) => d.summary.status === 'SUCCEEDED' || d.summary.status === 'PARTIAL');

export function ApplicationMap() {
  const { project, environment, error, refetch } = useEnvironment();
  if (error) return <Failure error={error} retry={() => void refetch()} />;
  if (!project) return <Loading />;
  if (!environment) return <p className="card empty">This environment was not found.</p>;
  return <Map project={project} environment={environment} />;
}

function Map({ project, environment }: { project: Project; environment: Environment }) {
  const { me } = useSession();
  const client = useQueryClient();
  const list = useDiscoveries(environment.id);
  const start = useMutation({
    mutationFn: () => api(`/environments/${environment.id}/discoveries`, 'POST'),
    onSettled: () => client.invalidateQueries({ queryKey: ['discoveries', environment.id] }),
  });
  const latest = list.data?.[0];
  const shown = usable(list.data);
  const open = project.status !== 'ARCHIVED' && environment.status !== 'DISABLED';
  const busy = start.isPending || latest?.summary.status === 'PENDING';
  return (
    <>
      <Header title="Application map" lead={`${project.name}, ${label(environment.name)}: what the browser found on the allowed routes.`}>
        <Button to={`/projects/${project.id}`}>Back to project</Button>
        {canManage(me.role) && open && <CheckConnection environment={environment} />}
        {canWrite(me.role) && me.role !== 'DEVELOPER' && open && (
          <button type="button" className="primary" aria-disabled={busy || undefined} onClick={() => !busy && start.mutate()}>
            {latest ? 'Discover again' : 'Discover pages'}
          </button>
        )}
      </Header>
      {start.error && (
        <p className="problem" role="alert">
          {start.error.message}
        </p>
      )}
      {!open && <p className="notice">{project.status === 'ARCHIVED' ? 'This project is archived and read-only.' : 'This environment is disabled.'}</p>}
      <section className="card pad">
        <dl>
          <dt>Environment</dt>
          <dd>
            <Badge value={environment.status} />
          </dd>
          <dt>Last check</dt>
          <dd>
            <LastCheck environment={environment} />
          </dd>
          <dt>Discovery</dt>
          <dd>
            <span role="status">{list.data && <Progress latest={latest} />}</span>
          </dd>
        </dl>
      </section>
      {list.error ? (
        <Failure error={list.error} retry={() => void list.refetch()} />
      ) : !list.data ? (
        <Loading />
      ) : shown ? (
        <Result key={shown.summary.id} id={shown.summary.id} checked={environment.lastCheck?.buildLabel ?? null} />
      ) : (
        latest?.summary.status !== 'PENDING' && <p className="card empty">No elements yet. Discovery opens each allowed route once. It follows no links.</p>
      )}
      <Journeys project={project} environment={environment} editable={open} hasMap={!!shown} />
    </>
  );
}

function Progress({ latest }: { latest?: Discovery }) {
  const time = useTime();
  if (!latest) return 'Never run';
  const s = latest.summary;
  if (s.status === 'PENDING') return `Running: ${s.finishedPages} of ${s.pageCount} pages read`;
  const end = { SUCCEEDED: 'All pages read', PARTIAL: 'Some pages could not be read', FAILED: 'Failed' }[s.status];
  return `${end}.${s.diagnosticCode ? ` ${explain(s.diagnosticCode)}` : ''} ${time(s.completedAt ?? s.createdAt)}, by ${s.requestedBy}`;
}

function Result({ id, checked }: { id: string; checked: string | null }) {
  const filters = useFilters(['q', 'part', 'verification']);
  const discovery = useQuery({ queryKey: ['discovery', id], queryFn: () => api<Discovery>(`/discoveries/${id}`) });
  const pages = discovery.data?.pages ?? [];
  const chosen = pages.find((p) => String(p.part) === filters.get('part'));
  const query = new URLSearchParams(filters.query);
  query.delete('part');
  if (chosen) {
    query.set('route', chosen.route);
    query.set('stateKey', chosen.stateKey);
  }
  const elements = useQuery({
    queryKey: ['elements', id, query.toString()],
    queryFn: () => api<Paged<DiscoveredElement>>(`/discoveries/${id}/elements?${query}`),
    enabled: !!discovery.data,
  });
  if (discovery.error) return <Failure error={discovery.error} retry={() => void discovery.refetch()} />;
  if (!discovery.data) return <Loading />;
  const build = discovery.data.summary.buildLabel;
  return (
    <>
      {discovery.data.outdated && <p className="notice">The environment has changed since this discovery. Discover again before you rely on it.</p>}
      {build && checked && build !== checked && <p className="notice">The application has a new build since this discovery. Discover again.</p>}
      <section className="card pad">
        <h2>Pages</h2>
        <Table caption="Pages" head={['Page', 'State', 'Result', 'Elements']}>
          {pages.map((p) => (
            <tr key={p.part}>
              <td className="wrap">{p.route}</td>
              <td>{p.stateKey}</td>
              <td>
                <Badge value={p.status} /> {p.errorCode && <span className="small">{explain(p.errorCode)}</span>}
              </td>
              <td>{p.elementCount}</td>
            </tr>
          ))}
        </Table>
        {build && <p className="small">Build: {build}</p>}
      </section>
      <section className="card pad">
        <h2>Elements</h2>
        <p className="small">
          “Found once” means that exactly one element on the live page matched. It is a count, not a prediction.
        </p>
        <div className="filters">
          <Search filters={filters} text="Search elements" />
          <Choice filters={filters} name="part" text="Page" options={pages.filter((p) => p.elementCount > 0).map((p) => [String(p.part), pageName(p)])} />
          <Choice filters={filters} name="verification" text="Status" options={Object.entries(STATUS)} />
        </div>
        {elements.error ? (
          <Failure error={elements.error} retry={() => void elements.refetch()} />
        ) : !elements.data ? (
          <Loading />
        ) : elements.data.items.length === 0 ? (
          <p>No element matches.</p>
        ) : (
          <>
            <Table caption="Elements" head={['ID', 'Page', 'Element', 'How it is found', 'Status']}>
              {elements.data.items.map((e) => (
                <tr key={e.id}>
                  <td>{e.elementKey}</td>
                  <td className="wrap">{pageName(e)}</td>
                  <td className="wrap">
                    {e.role && <span className="small">{e.role} </span>}
                    {e.accessibleName ?? e.text ?? e.testId ?? 'No name'}
                  </td>
                  <td className="wrap">{e.locator ? way(e.locator) : 'None'}</td>
                  <td>
                    <span className={`badge ${e.verification.toLowerCase()}`}>{STATUS[e.verification]}</span>
                    {e.verification === 'AMBIGUOUS' && <span className="small"> {e.matchCount} matches</span>}
                  </td>
                </tr>
              ))}
            </Table>
            <Pages of="elements" data={elements.data} go={(page) => filters.set('page', page ? String(page) : '')} />
          </>
        )}
      </section>
    </>
  );
}

const ACTIONS = {
  NAVIGATE: 'Open',
  CLICK: 'Click',
  FILL: 'Fill',
  SELECT_OPTION: 'Choose in',
  CHECK: 'Tick',
  UNCHECK: 'Untick',
  WAIT_FOR_VISIBLE: 'Wait for',
  ASSERT_VISIBLE: 'Expect to see',
  ASSERT_TEXT: 'Expect text in',
  ASSERT_URL_PATH: 'Expect to be on',
  ASSERT_VALUE: 'Expect the value of',
  ASSERT_COUNT: 'Expect how many of',
  SCREENSHOT: 'Take a picture',
} as const;
export const actionName = (action: keyof typeof ACTIONS) => ACTIONS[action];

function Journeys({ project, environment, editable, hasMap }: { project: Project; environment: Environment; editable: boolean; hasMap: boolean }) {
  const { me } = useSession();
  const client = useQueryClient();
  const time = useTime();
  const { data, error, refetch } = useQuery({
    queryKey: ['journeys', environment.id],
    queryFn: () => api<Journey[]>(`/environments/${environment.id}/journeys`),
  });
  const base = `/projects/${project.id}/environments/${environment.id}/journeys`;
  const edit = canWrite(me.role) && me.role !== 'DEVELOPER' && editable;
  const manage = canManage(me.role) && editable;
  const refresh = () => client.invalidateQueries({ queryKey: ['journeys', environment.id] });
  return (
    <section className="card pad">
      <div className="page-header">
        <h2>Journeys</h2>
        {edit && hasMap && <Button to={`${base}/new`}>Add journey</Button>}
      </div>
      <p className="small">
        A journey is a short list of steps that reaches a page state, such as signed in. Only approved journeys are run, and AI never writes them.
        {!hasMap && ' Discover the pages first, then choose elements from the result.'}
      </p>
      {error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data ? (
        <Loading />
      ) : data.length === 0 ? (
        <p>No journeys yet.</p>
      ) : (
        data.map((j) => (
          <article key={j.id} className="environment">
            <div className="page-header">
              <h3>
                {j.stateKey} <Badge value={j.status} />
              </h3>
              <div className="actions">
                {manage && j.status === 'DRAFT' && (
                  <Confirm action="Approve" title={`Approve ${j.stateKey}?`} run={() => api(`/journeys/${j.id}/approve`, 'POST', { version: j.version }).then(refresh)}>
                    <p>The browser will perform these steps in every discovery of this environment:</p>
                    <Steps journey={j} />
                  </Confirm>
                )}
                {edit && (
                  <Link className="button" to={`${base}/${j.id}`} aria-label={`Edit journey ${j.stateKey}`}>
                    Edit
                  </Link>
                )}
                {manage && (
                  <Confirm danger action="Delete" title={`Delete ${j.stateKey}?`} run={() => api(`/journeys/${j.id}`, 'DELETE').then(refresh)}>
                    <p>Later discoveries will not reach this state. Earlier results are kept.</p>
                  </Confirm>
                )}
              </div>
            </div>
            <Steps journey={j} />
            {j.approvedAt && (
              <p className="small">
                Approved by {j.approvedBy} {time(j.approvedAt)}
              </p>
            )}
          </article>
        ))
      )}
    </section>
  );
}

const Steps = ({ journey }: { journey: Journey }) => (
  <ol>
    {journey.steps.map((s) => (
      <li key={s.stepKey} className="wrap">
        {actionName(s.action)} {s.locator ? way(s.locator) : s.relativePath}
        {s.valueRef && ` with the value of ${s.valueRef}`}
        {s.literal !== undefined && ` with “${s.literal}”`}
        {s.option && `: “${s.option.value}”`}
      </li>
    ))}
  </ol>
);
