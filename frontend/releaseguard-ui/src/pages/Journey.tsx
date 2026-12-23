import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { useNavigate, useParams } from 'react-router';
import { api, type DiscoveredElement, type Discovery, type Environment, type Errors, type Journey, type JourneyAction, type Locator, type Paged } from '../api';
import { canWrite, useSession } from '../session';
import { Button, Failure, Field, found, Header, label, Loading, NoAccess, Problem, useForm } from '../ui';
import { actionName, pageName, usable, useDiscoveries, useEnvironment, way } from './ApplicationMap';

interface Draft {
  key: number;
  action: JourneyAction;
  path: string;
  element?: Chosen;
  ref: string;
  text: string;
  option: string;
}
const ACTIONS: JourneyAction[] = ['NAVIGATE', 'CLICK', 'FILL', 'SELECT_OPTION', 'CHECK', 'UNCHECK', 'WAIT_FOR_VISIBLE'];
let nextKey = 1;
const blank = (action: JourneyAction): Draft => ({ key: nextKey++, action, path: '', ref: '', text: '', option: '' });

const draftsOf = (journey?: Journey): Draft[] =>
  journey?.steps.map((s) => ({
    ...blank(s.action),
    path: s.relativePath ?? '',
    ref: s.valueRef ?? '',
    text: s.literal ?? '',
    option: s.option?.value ?? '',
    ...(s.source && s.locator && { element: { ...s.source, name: way(s.locator) } }),
  })) ?? [blank('NAVIGATE')];

const body = (d: Draft) => ({
  action: d.action,
  ...(d.action === 'NAVIGATE' ? { relativePath: d.path.trim() } : d.element && { element: { snapshotId: d.element.snapshotId, elementKey: d.element.elementKey } }),
  ...(d.action === 'FILL' && (d.ref ? { valueRef: d.ref } : { literal: d.text })),
  ...(d.action === 'SELECT_OPTION' && { option: d.option }),
});

export function checkJourney(state: string, steps: Draft[]): Errors {
  const errors: Record<string, string | undefined> = {
    stateKey: /^[a-z][a-z0-9-]{1,39}$/.test(state) && state !== 'anonymous' ? undefined : 'Use 2 to 40 small letters, numbers and -, such as signed-in.',
  };
  steps.forEach((s, i) => {
    errors[`steps[${i}]`] =
      i === 0 && s.action !== 'NAVIGATE'
        ? 'Start by opening a page.'
        : s.action === 'NAVIGATE'
          ? s.path.trim().startsWith('/')
            ? undefined
            : 'Give a path such as /login.'
          : !s.element
            ? 'Choose an element.'
            : s.action === 'SELECT_OPTION' && !s.option.trim()
              ? 'Give the option’s visible text.'
              : undefined;
  });
  return found(errors);
}

export const nameOf = (e: DiscoveredElement) => {
  const name = e.accessibleName ?? e.text;
  const id = e.testId && e.locator?.strategy === 'TEST_ID' ? (name ? ` (test ID ${e.testId})` : e.testId) : '';
  return `${e.role ? `${e.role} ` : ''}${name ?? ''}${id}` || way(e.locator as Locator);
};

export type Chosen = { snapshotId: string; elementKey: string; name: string };

export function ElementPicker({ discovery, step, change }: { discovery: Discovery; step: { element?: Chosen }; change: (part: { element: Chosen }) => void }) {
  const id = useId();
  const pages = discovery.pages.filter((p) => p.elementCount > 0);
  const [part, setPart] = useState('');
  const page = pages.find((p) => String(p.part) === part);
  const query = page && new URLSearchParams({ route: page.route, stateKey: page.stateKey, verification: 'VERIFIED', size: '300' });
  const { data, error } = useQuery({
    queryKey: ['elements', discovery.summary.id, String(query)],
    queryFn: () => api<Paged<DiscoveredElement>>(`/discoveries/${discovery.summary.id}/elements?${query}`),
    enabled: !!page,
  });
  return (
    <>
      <div>
        <label htmlFor={`${id}p`}>Page</label>
        <select id={`${id}p`} value={part} onChange={(e) => setPart(e.target.value)}>
          <option value="">{step.element ? 'Keep the chosen element' : 'Choose a page'}</option>
          {pages.map((p) => (
            <option key={p.part} value={p.part}>
              {pageName(p)}
            </option>
          ))}
        </select>
      </div>
      <div>
        <label htmlFor={`${id}e`}>Element</label>
        <select
          id={`${id}e`}
          value={step.element?.elementKey ?? ''}
          onChange={(e) => {
            const chosen = data?.items.find((x) => x.elementKey === e.target.value);
            if (chosen) change({ element: { snapshotId: discovery.summary.id, elementKey: chosen.elementKey, name: nameOf(chosen) } });
          }}
        >
          {!step.element && <option value="">{page ? 'Choose an element' : 'Choose a page first'}</option>}
          {step.element && !data?.items.some((e) => e.elementKey === step.element?.elementKey) && (
            <option value={step.element.elementKey}>{step.element.name}</option>
          )}
          {data?.items.map((e) => (
            <option key={e.id} value={e.elementKey}>
              {nameOf(e)}
            </option>
          ))}
        </select>
        {error && <span role="alert">{error.message}</span>}
      </div>
    </>
  );
}

function StepFields({ step, number, discovery, refs, error, change, remove }: {
  step: Draft;
  number: number;
  discovery: Discovery;
  refs: string[];
  error?: string;
  change: (part: Partial<Draft>) => void;
  remove?: () => void;
}) {
  const id = useId();
  return (
    <fieldset className="step">
      <legend>Step {number}</legend>
      <div className="step-fields">
        <div>
          <label htmlFor={`${id}a`}>Action</label>
          <select
            id={`${id}a`}
            value={step.action}
            aria-invalid={!!error || undefined}
            aria-describedby={error ? `${id}x` : undefined}
            onChange={(e) => change({ action: e.target.value as JourneyAction })}
          >
            {(number === 1 ? ACTIONS.slice(0, 1) : ACTIONS).map((a) => (
              <option key={a} value={a}>
                {actionName(a)}
              </option>
            ))}
          </select>
        </div>
        {step.action === 'NAVIGATE' ? (
          <div>
            <label htmlFor={`${id}n`}>Path</label>
            <input id={`${id}n`} maxLength={500} value={step.path} onChange={(e) => change({ path: e.target.value })} />
          </div>
        ) : (
          <ElementPicker discovery={discovery} step={step} change={change} />
        )}
        {step.action === 'FILL' && (
          <>
            <div>
              <label htmlFor={`${id}r`}>Value</label>
              <select id={`${id}r`} value={step.ref} onChange={(e) => change({ ref: e.target.value })}>
                <option value="">Typed text</option>
                {refs.map((r) => (
                  <option key={r} value={r}>
                    {r} (test account)
                  </option>
                ))}
              </select>
            </div>
            {!step.ref && (
              <div>
                <label htmlFor={`${id}t`}>Text to type</label>
                <input id={`${id}t`} maxLength={2000} autoComplete="off" value={step.text} onChange={(e) => change({ text: e.target.value })} />
              </div>
            )}
          </>
        )}
        {step.action === 'SELECT_OPTION' && (
          <div>
            <label htmlFor={`${id}o`}>Option text</label>
            <input id={`${id}o`} maxLength={200} value={step.option} onChange={(e) => change({ option: e.target.value })} />
          </div>
        )}
        {remove && (
          <button type="button" aria-label={`Remove step ${number}`} onClick={remove}>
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

function Form({ projectId, environment, discovery, journey, reload }: {
  projectId: string;
  environment: Environment;
  discovery: Discovery;
  journey?: Journey;
  reload: () => void;
}) {
  const navigate = useNavigate();
  const client = useQueryClient();
  const [state, setState] = useState(journey?.stateKey ?? '');
  const [steps, setSteps] = useState(() => draftsOf(journey));
  const back = `/projects/${projectId}/environments/${environment.id}/map`;
  const { form, errors, problem, busy, submit } = useForm(
    () =>
      journey
        ? api(`/journeys/${journey.id}`, 'PATCH', { steps: steps.map(body), version: journey.version })
        : api(`/environments/${environment.id}/journeys`, 'POST', { stateKey: state, steps: steps.map(body) }),
    () => {
      void client.invalidateQueries({ queryKey: ['journeys', environment.id] });
      void navigate(back);
    },
  );
  return (
    <form ref={form} className="card pad" noValidate onSubmit={(e) => void submit(e, checkJourney(state, steps))}>
      <Problem problem={problem} errors={errors} shown={['stateKey', 'steps']} reload={reload} />
      <Field label="Name of the state" name="stateKey" errors={errors} required hint="Where the steps lead, such as signed-in or cart-filled.">
        {(p) => <input {...p} maxLength={40} value={state} disabled={!!journey} onChange={(e) => setState(e.target.value)} />}
      </Field>
      {steps.map((step, i) => (
        <StepFields
          key={step.key}
          step={step}
          number={i + 1}
          discovery={discovery}
          refs={Object.keys(environment.credentialRefs ?? {})}
          error={errors[`steps[${i}]`]}
          change={(part) => setSteps((all) => all.map((s) => (s.key === step.key ? { ...s, ...part } : s)))}
          remove={i > 0 ? () => setSteps((all) => all.filter((s) => s.key !== step.key)) : undefined}
        />
      ))}
      {errors.steps && <div className="error">{errors.steps}</div>}
      <button type="button" disabled={steps.length >= 20} onClick={() => setSteps((all) => [...all, blank('CLICK')])}>
        Add step
      </button>
      <p className="small">For passwords, choose a test account reference. Never type a real password. Saving makes the journey a draft that needs approval.</p>
      <div className="actions">
        <Button to={back}>Cancel</Button>
        <button className="primary" aria-disabled={busy || undefined}>
          Save draft
        </button>
      </div>
    </form>
  );
}

export function JourneyForm() {
  const { journeyId } = useParams();
  const { me } = useSession();
  const { project, environment, error, refetch } = useEnvironment();
  const list = useDiscoveries(environment?.id);
  const latest = usable(list.data);
  const discovery = useQuery({
    queryKey: ['discovery', latest?.summary.id],
    queryFn: () => api<Discovery>(`/discoveries/${latest!.summary.id}`),
    enabled: !!latest,
  });
  const journeys = useQuery({
    queryKey: ['journeys', environment?.id],
    queryFn: () => api<Journey[]>(`/environments/${environment!.id}/journeys`),
    enabled: !!environment && !!journeyId,
  });
  const journey = journeys.data?.find((j) => j.id === journeyId);
  const problem = error ?? list.error ?? discovery.error ?? journeys.error;
  const reload = () => void Promise.all([refetch(), list.refetch(), journeys.refetch()]);
  return (
    <>
      <Header title={journeyId ? 'Edit journey' : 'Add journey'} lead={project && environment && `${project.name}, ${label(environment.name)}`} />
      {!canWrite(me.role) || me.role === 'DEVELOPER' ? (
        <NoAccess />
      ) : problem ? (
        <Failure error={problem} retry={reload} />
      ) : !project || (environment && !list.data) || (latest && !discovery.data) || (journeyId && environment && !journeys.data) ? (
        <Loading />
      ) : !environment || (journeyId && !journey) ? (
        <p className="card empty">This journey was not found.</p>
      ) : project.status === 'ARCHIVED' || environment.status === 'DISABLED' ? (
        <p className="card empty">This environment is read-only.</p>
      ) : !discovery.data ? (
        <p className="card empty">Discover the pages first. A journey uses elements from the result.</p>
      ) : (
        <Form key={journey?.version} projectId={project.id} environment={environment} discovery={discovery.data} journey={journey} reload={reload} />
      )}
    </>
  );
}
