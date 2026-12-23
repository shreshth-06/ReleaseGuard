import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router';
import { api, type Errors, type Paged, type Priority, type Project, type Requirement, type RequirementRow, type Revision } from '../api';
import { canTest, canWrite, useSession, useTime } from '../session';
import { Badge, Button, Choice, Confirm, Failure, Field, Header, found, length, Loading, NoAccess, Pages, Problem, Search, Table, useFilters, useForm } from '../ui';
import { Activity } from './Activity';
import { Hints, RequirementTests } from './Generation';

const PRIORITIES: [Priority, string][] = [['CRITICAL', 'Critical'], ['HIGH', 'High'], ['MEDIUM', 'Medium'], ['LOW', 'Low']];

const useProjects = (status = '') =>
  useQuery({ queryKey: ['projects', 'options', status], queryFn: () => api<Paged<Project>>(`/projects?size=100&sort=name${status && `&status=${status}`}`) });

export function Requirements() {
  const { me } = useSession();
  const time = useTime();
  const filters = useFilters(['q', 'projectId', 'status', 'priority', 'updatedFrom', 'updatedTo']);
  const projects = useProjects();
  const { data, error, refetch } = useQuery({
    queryKey: ['requirements', 'list', filters.query],
    queryFn: () => api<Paged<RequirementRow>>(`/requirements?${filters.query}`),
    placeholderData: keepPreviousData,
  });
  return (
    <>
      <Header title="Requirements" lead="User stories and the acceptance criteria that tests will prove.">
        {canWrite(me.role) && (
          <Button to="/requirements/new" primary>
            New requirement
          </Button>
        )}
      </Header>
      <div className="filters">
        <Search filters={filters} text="Search ID, title or description" />
        <Choice filters={filters} name="projectId" text="Project" options={projects.data?.items.map((p) => [p.id, p.name]) ?? []} />
        <Choice
          filters={filters}
          name="status"
          text="Status"
          options={[['DRAFT', 'Draft'], ['READY_FOR_GENERATION', 'Ready for generation'], ['TESTS_GENERATED', 'Tests generated'], ['IN_REVIEW', 'In review'], ['ACCEPTED', 'Accepted']]}
        />
        <Choice filters={filters} name="priority" text="Priority" options={PRIORITIES} />
        {(['updatedFrom', 'updatedTo'] as const).map((name) => (
          <label key={name} className="choice">
            {name === 'updatedFrom' ? 'Updated from (UTC)' : 'to'}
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
          <h2>{filters.active ? 'No matching requirements' : 'No requirements yet'}</h2>
          <p>{filters.active ? 'Try a different search or filter.' : 'Requirements describe what the application must do.'}</p>
          {filters.active && (
            <button type="button" onClick={filters.clear}>
              Clear filters
            </button>
          )}
        </section>
      ) : (
        <>
          <Table caption="Requirements" head={['ID', 'Title', 'Project', 'Status', 'Priority', 'Criteria', 'Updated']}>
            {data.items.map((r) => (
              <tr key={r.id}>
                <td className="nowrap">{r.displayKey}</td>
                <th scope="row">
                  <Link to={`/requirements/${r.id}`}>{r.title}</Link>
                </th>
                <td>{r.project.name}</td>
                <td>
                  <Badge value={r.status} />
                </td>
                <td>
                  <Badge value={r.priority} />
                </td>
                <td>{r.criteriaCount}</td>
                <td>{time(r.updatedAt)}</td>
              </tr>
            ))}
          </Table>
          <Pages of="requirements" data={data} go={(page) => filters.set('page', String(page))} />
        </>
      )}
    </>
  );
}

interface Row {
  id: number;
  key?: string;
  description: string;
}

function Form({ requirement, projectId: initial = '', reload }: { requirement?: Requirement; projectId?: string; reload?: () => void }) {
  const navigate = useNavigate();
  const client = useQueryClient();
  const projects = useProjects('ACTIVE');
  const next = useRef(0);
  const row = (description = '', key?: string): Row => ({ id: next.current++, description, ...(key && { key }) });
  const [projectId, setProject] = useState(requirement?.project.id ?? initial);
  const [title, setTitle] = useState(requirement?.title ?? '');
  const [description, setDescription] = useState(requirement?.description ?? '');
  const [priority, setPriority] = useState<Priority>(requirement?.priority ?? 'MEDIUM');
  const [tags, setTags] = useState(requirement?.tags.join(', ') ?? '');
  const [sourceReference, setSource] = useState(requirement?.sourceReference ?? '');
  const [criteria, setCriteria] = useState<Row[]>(() => requirement?.acceptanceCriteria.map((c) => row(c.description, c.key)) ?? [row()]);
  const ready = useRef(false);
  const add = useRef<HTMLButtonElement>(null);
  const list = useRef<HTMLOListElement>(null);
  const added = useRef(false);

  useEffect(() => {
    if (added.current) list.current?.querySelector<HTMLElement>('li:last-child textarea')?.focus();
    added.current = false;
  }, [criteria.length]);

  const tagList = tags.split(',').map((t) => t.trim()).filter(Boolean);
  const { form, errors, problem, busy, submit } = useForm(
    () => {
      const body = {
        title,
        description,
        priority,
        tags: tagList,
        sourceReference,
        acceptanceCriteria: criteria.map(({ key, description: text }) => ({ ...(key && { key }), description: text })),
        markReady: ready.current,
      };
      return requirement
        ? api<Requirement>(`/requirements/${requirement.id}`, 'PATCH', { ...body, version: requirement.version })
        : api<Requirement>('/requirements', 'POST', { ...body, projectId });
    },
    (saved) => {
      void client.invalidateQueries({ queryKey: ['requirements'] });
      void client.invalidateQueries({ queryKey: ['projects'] });
      void navigate(`/requirements/${saved.id}`);
    },
  );
  const check = (): Errors =>
    found({
      projectId: projectId ? undefined : 'Choose a project.',
      title: length(title, 5, 120),
      description: length(description, 25, 8000),
      tags: tagList.length > 10 ? 'Use at most 10 tags.' : tagList.some((t) => [...t].length > 30) ? 'Each tag needs 1 to 30 letters or numbers.' : undefined,
      ...Object.fromEntries(criteria.map((c, i) => [`acceptanceCriteria[${i}].description`, length(c.description, 5, 1000)])),
    });
  const revises = requirement && requirement.status !== 'DRAFT';
  return (
    <form ref={form} className="card narrow" noValidate onSubmit={(e) => void submit(e, check())}>
      {revises && <p className="notice">Saving a change makes a new revision and returns this requirement to Draft. Earlier revisions are kept.</p>}
      <Problem problem={problem} errors={errors} reload={reload} shown={['projectId', 'title', 'description', 'priority', 'tags', 'sourceReference', 'acceptanceCriteria']} />
      {requirement ? (
        <p>
          Project: <strong>{requirement.project.name}</strong>
        </p>
      ) : (
        <Field label="Project" name="projectId" errors={errors} required hint={projects.data?.items.length === 0 ? 'There is no active project yet. Create one first.' : undefined}>
          {(p) => (
            <select {...p} value={projectId} onChange={(e) => setProject(e.target.value)}>
              <option value="">Choose a project</option>
              {projects.data?.items.map((x) => (
                <option key={x.id} value={x.id}>
                  {x.name}
                </option>
              ))}
            </select>
          )}
        </Field>
      )}
      <Field label="Title" name="title" errors={errors} required>
        {(p) => <input {...p} maxLength={120} value={title} onChange={(e) => setTitle(e.target.value)} />}
      </Field>
      <Field label="User story or description" name="description" errors={errors} required hint="25 to 8,000 characters.">
        {(p) => <textarea {...p} rows={7} maxLength={8000} value={description} onChange={(e) => setDescription(e.target.value)} />}
      </Field>
      <fieldset>
        <legend>Acceptance criteria</legend>
        <p className="hint">Each one should state a single outcome that a test can check, such as “The total drops by 10 percent once”.</p>
        {errors.acceptanceCriteria && <div className="error">{errors.acceptanceCriteria}</div>}
        <ol ref={list} className="criteria">
          {criteria.map((c, i) => (
            <li key={c.id}>
              <Field label={c.key ?? `New criterion ${i + 1}`} name={`acceptanceCriteria[${i}].description`} errors={errors} required>
                {(p) => (
                  <textarea {...p} rows={2} maxLength={1000} value={c.description} onChange={(e) => setCriteria(criteria.map((x) => (x.id === c.id ? { ...x, description: e.target.value } : x)))} />
                )}
              </Field>
              {criteria.length > 1 && (
                <button
                  type="button"
                  aria-label={`Remove ${c.key ?? `new criterion ${i + 1}`}`}
                  onClick={() => {
                    setCriteria(criteria.filter((x) => x.id !== c.id));
                    add.current?.focus();
                  }}
                >
                  Remove
                </button>
              )}
            </li>
          ))}
        </ol>
        <button
          ref={add}
          type="button"
          disabled={criteria.length >= 30}
          onClick={() => {
            added.current = true;
            setCriteria([...criteria, row()]);
          }}
        >
          Add criterion
        </button>
      </fieldset>
      <Field label="Priority" name="priority" errors={errors} required>
        {(p) => (
          <select {...p} value={priority} onChange={(e) => setPriority(e.target.value as Priority)}>
            {PRIORITIES.map(([value, shown]) => (
              <option key={value} value={value}>
                {shown}
              </option>
            ))}
          </select>
        )}
      </Field>
      <Field label="Tags" name="tags" errors={errors} hint="Up to 10, separated by commas.">
        {(p) => <input {...p} value={tags} onChange={(e) => setTags(e.target.value)} />}
      </Field>
      <Field label="Source reference" name="sourceReference" errors={errors} hint="A ticket number or a web link. For information only.">
        {(p) => <input {...p} maxLength={500} value={sourceReference} onChange={(e) => setSource(e.target.value)} />}
      </Field>
      <div className="actions">
        <Button to={requirement ? `/requirements/${requirement.id}` : '/requirements'}>Cancel</Button>
        <button aria-disabled={busy || undefined} onClick={() => (ready.current = false)}>
          Save draft
        </button>
        <button className="primary" aria-disabled={busy || undefined} onClick={() => (ready.current = true)}>
          Save and mark ready
        </button>
      </div>
    </form>
  );
}

export function NewRequirement() {
  const { me } = useSession();
  const [params] = useSearchParams();
  return (
    <>
      <Header title="New requirement" />
      {canWrite(me.role) ? <Form projectId={params.get('projectId') ?? ''} /> : <NoAccess />}
    </>
  );
}

const useRequirement = () => {
  const { id } = useParams();
  return useQuery({ queryKey: ['requirements', id], queryFn: () => api<Requirement>(`/requirements/${id}`) });
};

export function EditRequirement() {
  const { me } = useSession();
  const { data, error, refetch } = useRequirement();
  return (
    <>
      <Header title="Edit requirement" lead={data?.displayKey} />
      {!canWrite(me.role) ? (
        <NoAccess />
      ) : error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data ? (
        <Loading />
      ) : data.project.status === 'ARCHIVED' ? (
        <p className="card empty">This project is archived and read-only. Restore it first.</p>
      ) : (
        <Form key={data.version} requirement={data} reload={() => void refetch()} />
      )}
    </>
  );
}

function Content({ item }: { item: Revision }) {
  return (
    <>
      <p className="story">{item.description}</p>
      <h3>Acceptance criteria</h3>
      <ul className="criteria-list">
        {item.acceptanceCriteria.map((c) => (
          <li key={c.key}>
            <strong>{c.key}</strong> {c.description}
          </li>
        ))}
      </ul>
      <dl>
        <dt>Tags</dt>
        <dd>{item.tags.join(', ') || 'None'}</dd>
        <dt>Source</dt>
        <dd>
          {item.sourceReference && /^https?:\/\//i.test(item.sourceReference) ? (
            <a href={item.sourceReference} target="_blank" rel="noopener noreferrer">
              {item.sourceReference}
            </a>
          ) : (
            (item.sourceReference ?? 'None')
          )}
        </dd>
      </dl>
    </>
  );
}

function History({ id }: { id: string }) {
  const time = useTime();
  const [page, setPage] = useState(0);
  const { data, error, refetch } = useQuery({
    queryKey: ['requirements', id, 'versions', page],
    queryFn: () => api<Paged<Revision>>(`/requirements/${id}/versions?size=10&page=${page}`),
  });
  return (
    <section className="card pad">
      <h2>Revisions</h2>
      {error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data ? (
        <Loading />
      ) : (
        <>
          {data.items.map((v) => (
            <details key={v.revision}>
              <summary>
                Revision {v.revision}: {v.title} <span className="small">{v.author}, {time(v.createdAt)}</span>
              </summary>
              <Content item={v} />
            </details>
          ))}
          <Pages of="revisions" data={data} go={setPage} />
        </>
      )}
    </section>
  );
}

export function RequirementDetail() {
  const { me } = useSession();
  const time = useTime();
  const navigate = useNavigate();
  const client = useQueryClient();
  const { data: r, error, refetch } = useRequirement();
  const ready = useForm(
    () => api(`/requirements/${r!.id}/mark-ready`, 'POST'),
    () => void client.invalidateQueries(),
  );
  if (error) return <Failure error={error} retry={() => void refetch()} />;
  if (!r) return <Loading />;
  const editable = canWrite(me.role) && r.project.status !== 'ARCHIVED';
  const draft = r.status === 'DRAFT';
  return (
    <>
      <Header title={r.title} lead={r.displayKey}>
        {editable && (
          <>
            <Button to={`/requirements/${r.id}/edit`}>Edit</Button>
            {draft && (
              <>
                <Confirm
                  danger
                  action="Delete draft"
                  title="Delete this draft?"
                  run={async () => {
                    await api(`/requirements/${r.id}`, 'DELETE');
                    await navigate('/requirements');
                    client.removeQueries({ queryKey: ['requirements'] });
                    void client.invalidateQueries({ queryKey: ['projects'] });
                  }}
                >
                  <p>{r.displayKey} disappears from every list. This cannot be undone here.</p>
                </Confirm>
                <form ref={ready.form} onSubmit={(e) => void ready.submit(e)}>
                  <button className="primary" aria-disabled={ready.busy || undefined}>
                    Mark ready
                  </button>
                </form>
              </>
            )}
            {!draft && <Button to={`/regression?requirementId=${r.id}`}>Related tests</Button>}
            {!draft && canTest(me.role) && (
              <Button to={`/requirements/${r.id}/generate`} primary>
                Generate tests
              </Button>
            )}
          </>
        )}
      </Header>
      <Problem problem={ready.problem} />
      <section className="card pad">
        <dl>
          <dt>Project</dt>
          <dd>
            <Link to={`/projects/${r.project.id}`}>{r.project.name}</Link>
          </dd>
          <dt>Status</dt>
          <dd>
            <Badge value={r.status} />
          </dd>
          <dt>Priority</dt>
          <dd>
            <Badge value={r.priority} />
          </dd>
          <dt>Revision</dt>
          <dd>{r.revision}</dd>
          <dt>Author</dt>
          <dd>{r.author}</dd>
          <dt>Updated</dt>
          <dd>{time(r.updatedAt)}</dd>
        </dl>
        <h2>User story</h2>
        <Content item={r} />
      </section>
      <Hints id={r.id} />
      <RequirementTests requirement={r} />
      <History id={r.id} />
      <Activity filter={`entityId=${r.id}`} />
    </>
  );
}
