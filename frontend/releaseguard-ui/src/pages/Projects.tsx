import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { api, type Member, type Paged, type Project, type RequirementRow } from '../api';
import { canManage, canWrite, useSession, useTime } from '../session';
import { Badge, Button, Choice, Confirm, Failure, Field, found, Header, label, length, Loading, NoAccess, Pages, Problem, Search, Table, useFilters, useForm } from '../ui';
import { Activity } from './Activity';
import { CheckConnection, LastCheck, waiting } from '../worker';
import { checkEnvironment, emptyEnvironment, environmentBody, EnvironmentFields, environmentFields } from './Environment';

export function Projects() {
  const { me } = useSession();
  const time = useTime();
  const filters = useFilters(['q', 'status', 'environment']);
  const { data, error, refetch } = useQuery({
    queryKey: ['projects', 'list', filters.query],
    queryFn: () => api<Paged<Project>>(`/projects?${filters.query}`),
    placeholderData: keepPreviousData,
  });
  return (
    <>
      <Header title="Projects" lead="The applications you test, and where they run.">
        {canManage(me.role) && (
          <Button to="/projects/new" primary>
            New project
          </Button>
        )}
      </Header>
      <div className="filters">
        <Search filters={filters} text="Search name, key or description" />
        <Choice filters={filters} name="status" text="Status" options={[['ACTIVE', 'Active'], ['ARCHIVED', 'Archived'], ['CONNECTION_ERROR', 'Connection error']]} />
        <Choice filters={filters} name="environment" text="Environment" options={[['DEVELOPMENT', 'Development'], ['QA', 'QA'], ['STAGING', 'Staging']]} />
      </div>
      {error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data ? (
        <Loading />
      ) : data.items.length === 0 ? (
        <section className="card empty">
          <h2>{filters.active ? 'No matching projects' : 'No projects yet'}</h2>
          <p>{filters.active ? 'Try a different search or filter.' : canManage(me.role) ? 'Create a project to register the first application.' : 'An administrator or QA lead can create the first one.'}</p>
          {filters.active && (
            <button type="button" onClick={filters.clear}>
              Clear filters
            </button>
          )}
        </section>
      ) : (
        <>
          <Table caption="Projects" head={['Project', 'Status', 'Environments', 'Requirements', 'Tests', 'Latest run', 'Owner', 'Updated']}>
            {data.items.map((p) => (
              <tr key={p.id}>
                <th scope="row">
                  <Link to={`/projects/${p.id}`}>{p.name}</Link>
                  <div className="small">{p.projectKey}</div>
                  <div className="small clip">{p.description}</div>
                </th>
                <td>
                  <Badge value={p.status} />
                </td>
                <td>
                  {p.environments.map((e) => (
                    <div key={e.id}>
                      {label(e.name)} <span className="small">{e.baseUrl}</span>
                    </div>
                  ))}
                </td>
                <td>{p.requirementCount}</td>
                <td>{p.testCaseCount}</td>
                <td>
                  <LatestRun project={p} />
                </td>
                <td>{p.owner.displayName}</td>
                <td>{time(p.updatedAt)}</td>
              </tr>
            ))}
          </Table>
          <Pages of="projects" data={data} go={(page) => filters.set('page', String(page))} />
        </>
      )}
    </>
  );
}

const LatestRun = ({ project: { latestRun: run } }: { project: Project }) =>
  run ? (
    <>
      <Link to={`/executions/${run.id}`}>{run.displayKey}</Link> <Badge value={run.status} />
    </>
  ) : (
    <>None</>
  );

const keyFrom = (name: string) => name.toUpperCase().replace(/[^A-Z0-9]+/g, '-').slice(0, 12).replace(/^-+|-+$/g, '');

function Form({ project, reload }: { project?: Project; reload?: () => void }) {
  const { me, workspace } = useSession();
  const navigate = useNavigate();
  const client = useQueryClient();
  const [name, setName] = useState(project?.name ?? '');
  const [key, setKey] = useState<string | null>(project?.projectKey ?? null);
  const [description, setDescription] = useState(project?.description ?? '');
  const [ownerUserId, setOwner] = useState(project?.owner.id ?? me.user.id);
  const [environment, setEnvironment] = useState(emptyEnvironment);
  const projectKey = key ?? keyFrom(name);
  const members = useQuery({ queryKey: ['members'], queryFn: () => api<Member[]>(`/workspaces/${workspace.id}/members`) });
  const { form, errors, problem, busy, submit } = useForm(
    () =>
      project
        ? api<Project>(`/projects/${project.id}`, 'PATCH', { name, description, ownerUserId, version: project.version })
        : api<Project>('/projects', 'POST', {
            name,
            projectKey,
            description,
            ownerUserId,
            initialEnvironment: { name: environment.name, browser: 'CHROMIUM', ...environmentBody(environment) },
          }),
    (saved) => {
      void client.invalidateQueries({ queryKey: ['projects'] });
      void navigate(`/projects/${saved.id}`);
    },
  );
  const check = () => ({
    ...found({
      name: length(name, 3, 80),
      projectKey: length(projectKey, 2, 12) ?? (/^[A-Z0-9][A-Z0-9-]*[A-Z0-9]$/.test(projectKey.trim()) ? undefined : 'Use letters, numbers and hyphens, without a hyphen at either end.'),
      description: length(description, 0, 500),
    }),
    ...(project ? {} : checkEnvironment(environment, 'initialEnvironment.')),
  });
  const owners = members.data?.filter((m) => m.status === 'ACTIVE') ?? [];
  const known = owners.some((m) => m.userId === ownerUserId);
  return (
    <form ref={form} className="card narrow" noValidate onSubmit={(e) => void submit(e, check())}>
      <Problem problem={problem} errors={errors} reload={reload} shown={['name', 'projectKey', 'description', 'ownerUserId', ...environmentFields.map((f) => `initialEnvironment.${f}`)]} />
      <Field label="Project name" name="name" errors={errors} required>
        {(p) => <input {...p} maxLength={80} value={name} onChange={(e) => setName(e.target.value)} />}
      </Field>
      <Field label="Project key" name="projectKey" errors={errors} required hint={project ? 'Part of every requirement ID, so it cannot change.' : 'Starts every requirement ID, such as SHOP-REQ-001. It cannot change later.'}>
        {(p) => <input {...p} maxLength={12} disabled={!!project} value={projectKey} onChange={(e) => setKey(e.target.value.toUpperCase())} />}
      </Field>
      <Field label="Description" name="description" errors={errors}>
        {(p) => <textarea {...p} rows={3} maxLength={500} value={description} onChange={(e) => setDescription(e.target.value)} />}
      </Field>
      <Field label="Owner" name="ownerUserId" errors={errors} required>
        {(p) => (
          <select {...p} value={ownerUserId} onChange={(e) => setOwner(e.target.value)}>
            {!known && <option value={ownerUserId}>{project?.owner.displayName ?? me.user.displayName}</option>}
            {owners.map((m) => (
              <option key={m.userId} value={m.userId}>
                {m.displayName}
              </option>
            ))}
          </select>
        )}
      </Field>
      {!project && (
        <fieldset>
          <legend>First environment</legend>
          <EnvironmentFields draft={environment} change={setEnvironment} errors={errors} prefix="initialEnvironment." />
        </fieldset>
      )}
      <div className="actions">
        <Button to={project ? `/projects/${project.id}` : '/projects'}>Cancel</Button>
        <button className="primary" aria-disabled={busy || undefined}>
          Save project
        </button>
      </div>
    </form>
  );
}

export function NewProject() {
  const { me } = useSession();
  return (
    <>
      <Header title="New project" lead="Register an application you are authorised to test." />
      {canManage(me.role) ? <Form /> : <NoAccess />}
    </>
  );
}

const useProject = () => {
  const { id } = useParams();
  return useQuery({ queryKey: ['projects', id], queryFn: () => api<Project>(`/projects/${id}`), refetchInterval: (q) => (q.state.data && waiting(q.state.data.environments) ? 2000 : false) });
};

export function EditProject() {
  const { me } = useSession();
  const { data, error, refetch } = useProject();
  return (
    <>
      <Header title="Edit project" lead={data?.name} />
      {!canManage(me.role) ? (
        <NoAccess />
      ) : error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data ? (
        <Loading />
      ) : data.status === 'ARCHIVED' ? (
        <p className="card empty">This project is archived and read-only. Restore it first.</p>
      ) : (
        <Form key={data.version} project={data} reload={() => void refetch()} />
      )}
    </>
  );
}

export function ProjectDetail() {
  const { me } = useSession();
  const time = useTime();
  const client = useQueryClient();
  const { data: project, error, refetch } = useProject();
  const requirements = useQuery({
    queryKey: ['requirements', 'list', 'project', project?.id],
    queryFn: () => api<Paged<RequirementRow>>(`/requirements?projectId=${project!.id}&size=5`),
    enabled: !!project,
  });
  if (error) return <Failure error={error} retry={() => void refetch()} />;
  if (!project) return <Loading />;
  const archived = project.status === 'ARCHIVED';
  const manage = canManage(me.role);
  const setArchived = async (action: 'archive' | 'restore') => {
    await api(`/projects/${project.id}/${action}`, 'POST');
    await client.invalidateQueries();
  };
  return (
    <>
      <Header title={project.name} lead={project.description}>
        {manage && !archived && <Button to={`/projects/${project.id}/edit`}>Edit</Button>}
        {manage &&
          (archived ? (
            <Confirm key="restore" action="Restore" title="Restore this project?" run={() => setArchived('restore')}>
              <p>It can be edited and tested again.</p>
            </Confirm>
          ) : (
            <Confirm key="archive" action="Archive" title="Archive this project?" run={() => setArchived('archive')}>
              <p>It becomes read-only and its history is kept. You can restore it later.</p>
            </Confirm>
          ))}
      </Header>
      {archived && <p className="notice">This project is archived and read-only.</p>}
      <section className="card pad">
        <h2>Summary</h2>
        <dl>
          <dt>Key</dt>
          <dd>{project.projectKey}</dd>
          <dt>Status</dt>
          <dd>
            <Badge value={project.status} />
          </dd>
          <dt>Owner</dt>
          <dd>{project.owner.displayName}</dd>
          <dt>Updated</dt>
          <dd>{time(project.updatedAt)}</dd>
        </dl>
      </section>
      <section className="card pad">
        <div className="page-header">
          <h2>Environments</h2>
          {manage && !archived && project.environments.length < 3 && <Button to={`/projects/${project.id}/environments/new`}>Add environment</Button>}
        </div>
        {project.environments.map((e) => (
          <article key={e.id} className="environment">
            <div className="page-header">
              <h3>
                {label(e.name)} <Badge value={e.status} />
              </h3>
              <div className="actions">
                {manage && !archived && e.status !== 'DISABLED' && <CheckConnection environment={e} />}
                <Link className="button" to={`/projects/${project.id}/environments/${e.id}/map`} aria-label={`Application map of ${label(e.name)}`}>
                  Application map
                </Link>
                {manage && !archived && (
                  <Link className="button" to={`/projects/${project.id}/environments/${e.id}`} aria-label={`Edit ${label(e.name)} environment`}>
                    Edit
                  </Link>
                )}
              </div>
            </div>
            <dl>
              <dt>Base URL</dt>
              <dd>{e.baseUrl ?? 'Hidden for viewers'}</dd>
              <dt>Allowed routes</dt>
              <dd>{e.allowedRoutePrefixes.join(', ')}</dd>
              <dt>Health check</dt>
              <dd>{e.healthCheckPath ?? 'None'}</dd>
              {e.credentialRefs && (
                <>
                  <dt>Test account references</dt>
                  <dd>{Object.entries(e.credentialRefs).map(([name, ref]) => `${name} = ${ref}`).join(', ') || 'None'}</dd>
                </>
              )}
              <dt>Last check</dt>
              <dd>
                <LastCheck environment={e} />
              </dd>
              <dt>Configuration version</dt>
              <dd>{e.configurationVersion}</dd>
            </dl>
          </article>
        ))}
      </section>
      <section className="card pad">
        <div className="page-header">
          <h2>Requirements ({project.requirementCount})</h2>
          <div className="actions">
            <Button to={`/requirements?projectId=${project.id}`}>View all</Button>
            {canWrite(me.role) && !archived && <Button to={`/requirements/new?projectId=${project.id}`}>New requirement</Button>}
          </div>
        </div>
        {requirements.error ? (
          <Failure error={requirements.error} retry={() => void requirements.refetch()} />
        ) : !requirements.data ? (
          <Loading />
        ) : requirements.data.items.length === 0 ? (
          <p>No requirements yet.</p>
        ) : (
          <ul className="activity">
            {requirements.data.items.map((r) => (
              <li key={r.id}>
                <Link to={`/requirements/${r.id}`}>
                  {r.displayKey}: {r.title}
                </Link>{' '}
                <Badge value={r.status} />
              </li>
            ))}
          </ul>
        )}
        <p>
          <Link to={`/test-cases?projectId=${project.id}`}>Test cases ({project.testCaseCount})</Link>
        </p>
        <p>
          <Link to={`/executions?projectId=${project.id}`}>Test runs</Link>. Latest: <LatestRun project={project} />
        </p>
        <p>
          <Link to={`/bugs?projectId=${project.id}`}>Bug reports</Link>
        </p>
      </section>
      <Activity filter={`projectId=${project.id}`} />
    </>
  );
}
