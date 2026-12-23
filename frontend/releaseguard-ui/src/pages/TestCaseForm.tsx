import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useId, useRef, useState } from 'react';
import { useNavigate, useParams, useSearchParams } from 'react-router';
import { api, type Discovery, type Environment, type Errors, type Paged, type Priority, type Project, type Requirement, type RequirementRow, type TestAction, type TestCase, type TestStep, type TestType } from '../api';
import { canTest, useSession } from '../session';
import { Button, Failure, Field, found, Header, label, length, Loading, NoAccess, Problem, useForm } from '../ui';
import { actionName, usable, useDiscoveries, way } from './ApplicationMap';
import { ElementPicker, type Chosen } from './Journey';
import { PRIORITIES, TYPES } from './TestCases';

interface Draft {
  key: number;
  action: TestAction;
  element?: Chosen;
  unresolved: string;
  path: string;
  ref: string;
  text: string;
  contains: boolean;
  count: string;
  criterion: string;
  timeout: number;
}
const ASSERTIONS: TestAction[] = ['ASSERT_VISIBLE', 'ASSERT_TEXT', 'ASSERT_VALUE', 'ASSERT_COUNT', 'ASSERT_URL_PATH'];
const ACTIONS: TestAction[] = ['NAVIGATE', 'CLICK', 'FILL', 'SELECT_OPTION', 'CHECK', 'UNCHECK', 'WAIT_FOR_VISIBLE', ...ASSERTIONS, 'SCREENSHOT'];
const onPage = (a: TestAction) => a === 'NAVIGATE' || a === 'ASSERT_URL_PATH';
const onElement = (a: TestAction) => !onPage(a) && a !== 'SCREENSHOT';
const TEXT: Partial<Record<TestAction, string>> = { FILL: 'Text to type', ASSERT_VALUE: 'Expected value', SELECT_OPTION: 'Option text', ASSERT_TEXT: 'Expected text', SCREENSHOT: 'Name of the picture' };
let nextKey = 1;
const blank = (action: TestAction): Draft => ({ key: nextKey++, action, unresolved: '', path: '', ref: '', text: '', contains: false, count: '1', criterion: '', timeout: 15 });

const draftOf = (s: TestStep): Draft => ({
  ...blank(s.action),
  unresolved: s.unresolved ?? '',
  path: s.relativePath ?? s.expectedPath ?? '',
  ref: s.valueRef ?? s.expectedValueRef ?? '',
  text: s.literal ?? s.expectedText ?? s.expectedValue ?? s.option?.value ?? s.label ?? '',
  contains: s.matchMode === 'CONTAINS',
  count: String(s.expectedCount ?? 1),
  criterion: s.criterionId ?? '',
  timeout: s.timeoutSeconds,
  ...(s.source && s.locator && { element: { ...s.source, name: way(s.locator) } }),
});

const body = (d: Draft) => ({
  action: d.action,
  timeoutSeconds: d.timeout,
  ...(d.criterion && { criterionId: d.criterion }),
  ...(onElement(d.action) && (d.element ? { snapshotId: d.element.snapshotId, elementRef: d.element.elementKey } : d.unresolved && { unresolved: d.unresolved })),
  ...(d.action === 'NAVIGATE' && { relativePath: d.path.trim() }),
  ...(d.action === 'ASSERT_URL_PATH' && { expectedPath: d.path.trim() }),
  ...(d.action === 'FILL' && (d.ref ? { valueRef: d.ref } : { literal: d.text })),
  ...(d.action === 'ASSERT_VALUE' && (d.ref ? { expectedValueRef: d.ref } : { expectedValue: d.text })),
  ...(d.action === 'SELECT_OPTION' && { option: d.text }),
  ...(d.action === 'ASSERT_TEXT' && { expectedText: d.text, matchMode: d.contains ? 'CONTAINS' : 'EXACT' }),
  ...(d.action === 'ASSERT_COUNT' && { expectedCount: Number(d.count) }),
  ...(d.action === 'SCREENSHOT' && { label: d.text.trim() }),
});

const problemOf = (d: Draft): string | undefined => {
  if (onPage(d.action) && !d.path.trim().startsWith('/')) return 'Give a path such as /login.';
  if (['SELECT_OPTION', 'ASSERT_TEXT', 'SCREENSHOT'].includes(d.action) && !d.text.trim()) return `${TEXT[d.action]} is required.`;
  if (d.action === 'ASSERT_COUNT' && !/^\d{1,4}$/.test(d.count)) return 'Give a whole number.';
  return undefined;
};

function StepFields({ name, step, actions, discovery, refs, criteria, error, change, remove }: {
  name: string;
  step: Draft;
  actions: TestAction[];
  discovery?: Discovery;
  refs: string[];
  criteria: string[];
  error?: string;
  change: (part: Partial<Draft>) => void;
  remove?: () => void;
}) {
  const id = useId();
  const { action } = step;
  const valued = action === 'FILL' || action === 'ASSERT_VALUE';
  return (
    <fieldset className="step">
      <legend>{name}</legend>
      {onElement(action) && !step.element && step.unresolved && <p className="unresolved">Choose an element: {step.unresolved}</p>}
      <div className="step-fields">
        <div>
          <label htmlFor={`${id}a`}>Action</label>
          <select
            id={`${id}a`}
            value={action}
            aria-invalid={!!error || undefined}
            aria-describedby={error ? `${id}x` : undefined}
            onChange={(e) => change({ action: e.target.value as TestAction })}
          >
            {actions.map((a) => (
              <option key={a} value={a}>
                {actionName(a)}
              </option>
            ))}
          </select>
        </div>
        {onPage(action) && (
          <div>
            <label htmlFor={`${id}n`}>Path</label>
            <input id={`${id}n`} maxLength={500} value={step.path} onChange={(e) => change({ path: e.target.value })} />
          </div>
        )}
        {onElement(action) && (discovery ? <ElementPicker discovery={discovery} step={step} change={change} /> : <p>{step.element?.name ?? 'Discover the pages first, then choose an element.'}</p>)}
        {valued && (
          <div>
            <label htmlFor={`${id}r`}>Value</label>
            <select id={`${id}r`} value={step.ref} onChange={(e) => change({ ref: e.target.value })}>
              <option value="">Typed text</option>
              {[...new Set([...refs, ...(step.ref ? [step.ref] : [])])].map((r) => (
                <option key={r} value={r}>
                  {r} (test account)
                </option>
              ))}
            </select>
          </div>
        )}
        {action === 'ASSERT_TEXT' && (
          <div>
            <label htmlFor={`${id}m`}>Comparison</label>
            <select id={`${id}m`} value={String(step.contains)} onChange={(e) => change({ contains: e.target.value === 'true' })}>
              <option value="false">Is exactly</option>
              <option value="true">Contains</option>
            </select>
          </div>
        )}
        {TEXT[action] && !(valued && step.ref) && (
          <div>
            <label htmlFor={`${id}t`}>{TEXT[action]}</label>
            <input id={`${id}t`} maxLength={action === 'SCREENSHOT' ? 80 : action === 'SELECT_OPTION' ? 200 : 2000} autoComplete="off" value={step.text} onChange={(e) => change({ text: e.target.value })} />
          </div>
        )}
        {action === 'ASSERT_COUNT' && (
          <div>
            <label htmlFor={`${id}c`}>How many</label>
            <input id={`${id}c`} inputMode="numeric" maxLength={4} value={step.count} onChange={(e) => change({ count: e.target.value })} />
          </div>
        )}
        {action.startsWith('ASSERT') && criteria.length > 0 && (
          <div>
            <label htmlFor={`${id}p`}>Proves</label>
            <select id={`${id}p`} value={step.criterion} onChange={(e) => change({ criterion: e.target.value })}>
              <option value="">No single criterion</option>
              {criteria.map((c) => (
                <option key={c}>{c}</option>
              ))}
            </select>
          </div>
        )}
        {remove && (
          <button type="button" aria-label={`Remove ${name.toLowerCase()}`} onClick={remove}>
            Remove
          </button>
        )}
      </div>
      {error && (
        <div id={`${id}x`} className="error">
          {error}
        </div>
      )}
    </fieldset>
  );
}

function Form({ test, environment, requirement, projectId, reload }: { test?: TestCase; environment: Environment; requirement?: Requirement; projectId: string; reload: () => void }) {
  const navigate = useNavigate();
  const client = useQueryClient();
  const plan = test?.current.plan;
  const list = useDiscoveries(environment.id);
  const latest = usable(list.data);
  const discovery = useQuery({ queryKey: ['discovery', latest?.summary.id], queryFn: () => api<Discovery>(`/discoveries/${latest!.summary.id}`), enabled: !!latest });
  const [title, setTitle] = useState(plan?.title ?? '');
  const [objective, setObjective] = useState(plan?.objective ?? '');
  const [testType, setType] = useState<TestType>(plan?.testType ?? 'FUNCTIONAL');
  const [priority, setPriority] = useState<Priority>(plan?.priority ?? requirement?.priority ?? 'MEDIUM');
  const [criteria, setCriteria] = useState(plan?.criterionIds ?? []);
  const [preconditions, setPreconditions] = useState(plan?.preconditions.join('\n') ?? '');
  const [questions, setQuestions] = useState(test?.current.questions ?? []);
  const [steps, setSteps] = useState(() => plan?.steps.map(draftOf) ?? [blank('NAVIGATE')]);
  const [results, setResults] = useState(() => plan?.expectedAssertions.map(draftOf) ?? [blank('ASSERT_VISIBLE')]);
  const asks = useRef(true);
  const back = test ? `/test-cases/${test.summary.id}` : requirement ? `/requirements/${requirement.id}` : '/test-cases';
  const known = requirement?.acceptanceCriteria.map((c) => c.key) ?? [];
  const named = criteria.filter((c) => known.includes(c));
  const step = (d: Draft) => body(named.includes(d.criterion) ? d : { ...d, criterion: '' });
  const { form, errors, problem, busy, submit } = useForm(
    () => {
      const content = {
        title,
        objective,
        testType,
        priority,
        criterionIds: named,
        preconditions: preconditions.split('\n').map((p) => p.trim()).filter(Boolean),
        questions,
        steps: steps.map(step),
        expectedAssertions: results.map(step),
        submit: asks.current,
      };
      return test
        ? api<TestCase>(`/test-cases/${test.summary.id}/draft`, 'PATCH', { ...content, version: test.summary.version })
        : api<TestCase>('/test-cases', 'POST', { ...content, projectId, environmentId: environment.id, ...(requirement && { requirementId: requirement.id }) });
    },
    (saved) => {
      for (const key of ['test-cases', 'coverage', 'requirements', 'projects', 'audit']) void client.invalidateQueries({ queryKey: [key] });
      void navigate(`/test-cases/${saved.summary.id}`);
    },
  );
  const check = (): Errors =>
    found({
      title: length(title, 5, 160),
      objective: length(objective, 10, 2000),
      criterionIds: requirement && !named.length && testType !== 'EXPLORATORY' ? 'Choose at least one, or make the test exploratory.' : undefined,
      ...Object.fromEntries(steps.map((s, i) => [`steps[${i}]`, problemOf(s)])),
      ...Object.fromEntries(results.map((s, i) => [`expectedAssertions[${i}]`, problemOf(s)])),
    });
  if (list.error ?? discovery.error) return <Failure error={(list.error ?? discovery.error)!} retry={() => void Promise.all([list.refetch(), discovery.refetch()])} />;
  if (!list.data || (latest && !discovery.data)) return <Loading />;
  const rows = (field: 'steps' | 'expectedAssertions', all: Draft[], set: typeof setSteps) =>
    all.map((s, i) => (
      <StepFields
        key={s.key}
        name={field === 'steps' ? `Step ${i + 1}` : `Expected result ${i + 1}`}
        step={s}
        actions={field === 'expectedAssertions' ? ASSERTIONS : i === 0 ? ['NAVIGATE'] : ACTIONS}
        discovery={discovery.data}
        refs={Object.keys(environment.credentialRefs ?? {})}
        criteria={named}
        error={errors[`${field}[${i}]`] ?? errors[`${field}[${i}].locator`]}
        change={(part) => set((old) => old.map((x) => (x.key === s.key ? { ...x, ...part } : x)))}
        remove={(field === 'steps' ? i > 0 : all.length > 1) ? () => set((old) => old.filter((x) => x.key !== s.key)) : undefined}
      />
    ));
  return (
    <form ref={form} className="card pad" noValidate onSubmit={(e) => void submit(e, check())}>
      {test && <p className="notice">A changed test is saved as a new version and needs a new approval. Earlier versions are kept.</p>}
      <Problem problem={problem} errors={errors} reload={reload} shown={['title', 'objective', 'testType', 'priority', 'criterionIds', 'preconditions', 'steps', 'expectedAssertions']} />
      <Field label="Title" name="title" errors={errors} required>
        {(p) => <input {...p} maxLength={160} value={title} onChange={(e) => setTitle(e.target.value)} />}
      </Field>
      <Field label="Objective" name="objective" errors={errors} required hint="What this test shows, in 10 to 2,000 characters.">
        {(p) => <textarea {...p} rows={2} maxLength={2000} value={objective} onChange={(e) => setObjective(e.target.value)} />}
      </Field>
      <div className="step-fields">
        <Field label="Type" name="testType" errors={errors} required>
          {(p) => (
            <select {...p} value={testType} onChange={(e) => setType(e.target.value as TestType)}>
              {TYPES.map((t) => (
                <option key={t} value={t}>
                  {label(t)}
                </option>
              ))}
            </select>
          )}
        </Field>
        <Field label="Priority" name="priority" errors={errors} required>
          {(p) => (
            <select {...p} value={priority} onChange={(e) => setPriority(e.target.value as Priority)}>
              {PRIORITIES.map((t) => (
                <option key={t} value={t}>
                  {label(t)}
                </option>
              ))}
            </select>
          )}
        </Field>
      </div>
      {requirement && (
        <fieldset>
          <legend>Proves these criteria of {requirement.displayKey}</legend>
          {requirement.acceptanceCriteria.map((c) => (
            <label key={c.key} className="tick">
              <input type="checkbox" checked={criteria.includes(c.key)} onChange={(e) => setCriteria(e.target.checked ? [...criteria, c.key] : criteria.filter((x) => x !== c.key))} />
              <span>
                <strong>{c.key}</strong> {c.description}
              </span>
            </label>
          ))}
          {errors.criterionIds && <div className="error">{errors.criterionIds}</div>}
        </fieldset>
      )}
      {questions.length > 0 && (
        <fieldset>
          <legend>Open questions</legend>
          <p className="hint">Change the test if needed, then mark each question as settled. All must be settled before approval.</p>
          {questions.map((q, i) => (
            <p key={i} className="actions">
              <span>{q}</span>
              <button type="button" aria-label={`Settled: ${q}`} onClick={() => setQuestions(questions.filter((_, n) => n !== i))}>
                Settled
              </button>
            </p>
          ))}
        </fieldset>
      )}
      <Field label="Before it starts" name="preconditions" errors={errors} hint="One condition per line.">
        {(p) => <textarea {...p} rows={2} value={preconditions} onChange={(e) => setPreconditions(e.target.value)} />}
      </Field>
      <h2>Steps</h2>
      {!discovery.data && <p className="notice">No pages have been discovered in {label(environment.name)}, so no element can be chosen yet.</p>}
      {rows('steps', steps, setSteps)}
      <button type="button" disabled={steps.length >= 30} onClick={() => setSteps([...steps, blank('CLICK')])}>
        Add step
      </button>
      <h2>Expected results</h2>
      {rows('expectedAssertions', results, setResults)}
      <button type="button" disabled={results.length >= 30} onClick={() => setResults([...results, blank('ASSERT_VISIBLE')])}>
        Add expected result
      </button>
      <p className="small">For account data, choose a test account reference. Never type a real password.</p>
      <div className="actions">
        <Button to={back}>Cancel</Button>
        <button aria-disabled={busy || undefined} onClick={() => (asks.current = false)}>
          Save draft
        </button>
        <button className="primary" aria-disabled={busy || undefined} onClick={() => (asks.current = true)}>
          Save for review
        </button>
      </div>
    </form>
  );
}

const useOne = <T,>(kind: string, id?: string | null) => useQuery({ queryKey: [kind, id], queryFn: () => api<T>(`/${kind}/${id}`), enabled: !!id });

export function EditTestCase() {
  const { id } = useParams();
  const { me } = useSession();
  const test = useOne<TestCase>('test-cases', id);
  const project = useOne<Project>('projects', test.data?.summary.project.id);
  const requirement = useOne<Requirement>('requirements', test.data?.summary.requirement?.id);
  const environment = project.data?.environments.find((e) => e.id === test.data?.current.environmentId);
  const error = test.error ?? project.error ?? requirement.error;
  const reload = () => void Promise.all([test.refetch(), requirement.refetch()]);
  return (
    <>
      <Header title="Edit test case" lead={test.data?.summary.displayKey} />
      {!canTest(me.role) ? (
        <NoAccess />
      ) : error ? (
        <Failure error={error} retry={reload} />
      ) : !test.data || !project.data || (test.data.summary.requirement && !requirement.data) ? (
        <Loading />
      ) : project.data.status === 'ARCHIVED' || test.data.summary.status === 'ARCHIVED' || environment?.status === 'DISABLED' ? (
        <p className="card empty">This test case is read-only.</p>
      ) : !environment ? (
        <p className="card empty">The environment of this test was not found.</p>
      ) : (
        <Form key={test.data.summary.version} test={test.data} environment={environment} requirement={requirement.data} projectId={project.data.id} reload={reload} />
      )}
    </>
  );
}

export function NewTestCase() {
  const { me } = useSession();
  const [params, setParams] = useSearchParams();
  const projectId = params.get('projectId') ?? '';
  const requirementId = params.get('requirementId') ?? '';
  const projects = useQuery({ queryKey: ['projects', 'options', 'ACTIVE'], queryFn: () => api<Paged<Project>>('/projects?size=100&sort=name&status=ACTIVE') });
  const requirements = useQuery({
    queryKey: ['requirements', 'options', projectId],
    queryFn: () => api<Paged<RequirementRow>>(`/requirements?size=100&projectId=${projectId}`),
    enabled: !!projectId,
  });
  const project = useOne<Project>('projects', projectId);
  const requirement = useOne<Requirement>('requirements', requirementId);
  const environments = project.data?.environments.filter((e) => e.status !== 'DISABLED') ?? [];
  const environment = environments.find((e) => e.id === params.get('environmentId')) ?? environments[0];
  const set = (name: string, value: string) =>
    setParams((old) => {
      const next = new URLSearchParams(old);
      if (name === 'projectId') for (const key of ['requirementId', 'environmentId']) next.delete(key);
      if (value) next.set(name, value);
      else next.delete(name);
      return next;
    });
  const error = projects.error ?? project.error ?? requirement.error;
  const focus = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!projectId) focus.current?.querySelector('select')?.focus();
  }, [projectId]);
  if (!canTest(me.role))
    return (
      <>
        <Header title="Write a test" />
        <NoAccess />
      </>
    );
  return (
    <>
      <Header title="Write a test" lead="Built from the discovered elements. It needs a review like any other test." />
      {error ? (
        <Failure error={error} retry={() => void Promise.all([projects.refetch(), project.refetch(), requirement.refetch()])} />
      ) : (
        <>
          <div ref={focus} className="filters">
            <label className="choice">
              Project
              <select value={projectId} onChange={(e) => set('projectId', e.target.value)}>
                <option value="">Choose a project</option>
                {projects.data?.items.map((p) => (
                  <option key={p.id} value={p.id}>
                    {p.name}
                  </option>
                ))}
              </select>
            </label>
            {projectId && (
              <label className="choice">
                Requirement
                <select value={requirementId} onChange={(e) => set('requirementId', e.target.value)}>
                  <option value="">None</option>
                  {requirements.data?.items.map((r) => (
                    <option key={r.id} value={r.id}>
                      {r.displayKey}: {r.title}
                    </option>
                  ))}
                </select>
              </label>
            )}
            {environments.length > 1 && (
              <label className="choice">
                Environment
                <select value={environment?.id} onChange={(e) => set('environmentId', e.target.value)}>
                  {environments.map((e) => (
                    <option key={e.id} value={e.id}>
                      {label(e.name)}
                    </option>
                  ))}
                </select>
              </label>
            )}
          </div>
          {!projectId ? (
            <p className="card empty">Choose a project first.</p>
          ) : !project.data || (requirementId && !requirement.data) ? (
            <Loading />
          ) : !environment ? (
            <p className="card empty">This project has no active environment.</p>
          ) : (
            <Form key={`${environment.id}${requirementId}`} environment={environment} requirement={requirementId ? requirement.data : undefined} projectId={projectId} reload={() => undefined} />
          )}
        </>
      )}
    </>
  );
}
