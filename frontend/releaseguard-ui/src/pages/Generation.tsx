import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { api, type Coverage, type GenerationJob, type Project, type Requirement } from '../api';
import { canTest, useSession, useTime } from '../session';
import { Badge, Button, Confirm, Failure, Field, found, Header, label, length, Loading, NoAccess, Problem, Table, useForm } from '../ui';
import { usable, useDiscoveries } from './ApplicationMap';

const running = (job?: GenerationJob) => job?.status === 'QUEUED' || job?.status === 'RUNNING';

const useCoverage = (id?: string) =>
  useQuery({
    queryKey: ['coverage', id],
    queryFn: () => api<Coverage>(`/requirements/${id}/coverage`),
    enabled: !!id,
    refetchInterval: (q) => (running(q.state.data?.generations[0]) ? 1500 : false),
  });

export const Simulated = () => <span className="badge simulated">Simulated result</span>;

export const ERRORS: Record<string, string> = {
  AI_RATE_LIMITED: 'The AI provider is busy and asked to wait. Try again in a few minutes.',
  AI_QUOTA_EXCEEDED: 'The AI provider account has no quota left.',
  AI_PROVIDER_ERROR: 'The AI provider had an error. Try again later.',
  AI_TIMEOUT: 'The AI provider took too long. Try again, or ask for fewer tests.',
  AI_UNREACHABLE: 'The AI provider could not be reached.',
  AI_KEY_REFUSED: 'The AI provider refused the key. An administrator must check it.',
  AI_REQUEST_REFUSED: 'The AI provider did not accept the request. An administrator must check the settings.',
  AI_REFUSED: 'The AI declined to answer. Try other wording.',
  AI_CUT_OFF: 'The answer was cut off at the size limit. Ask for fewer tests.',
  AI_UNREADABLE: 'The answer could not be read.',
  AI_INVALID_ANSWER: 'The answer did not follow the required format, so nothing was saved.',
  NO_USABLE_TESTS: 'No proposed test passed the checks. Nothing was saved.',
  REQUIREMENT_CHANGED: 'The requirement was revised meanwhile. Nothing was saved.',
  REQUESTER_REMOVED: 'The person who asked is no longer a member.',
  PROMPT_TOO_LARGE: 'There is more text and more elements than one request may hold. Discover fewer pages.',
  PROMPT_HAS_SECRET: 'Not sent: the text looks like it holds a password or key. Remove it and try again.',
  PROMPT_HAS_HEALTH_PATH: 'Not sent: the text names the health page, which must stay out of AI requests.',
  PROMPT_HAS_BUILD_LABEL: 'Not sent: the text names the build label, which could give defects away.',
  NOT_STARTED: 'It did not start in time. The AI settings may have changed. Ask again.',
  INTERRUPTED: 'It was interrupted. Ask again.',
  INTERNAL_ERROR: 'Something went wrong in ReleaseGuard. Try again. If it happens again, an administrator can look into the log.',
};
const REFUSED: Record<string, string> = {
  DUPLICATE: 'does the same as another test',
  TOO_MANY: 'more tests than you asked for',
  CRITERION_UNKNOWN: 'names a criterion that does not exist',
  CRITERION_MISSING: 'names no criterion',
  ROUTE_NOT_ALLOWED: 'opens a page that is not allowed',
  ACTION_NOT_ALLOWED: 'uses an action that is not allowed',
};
const COUNTS: [string, string][] = [['3_TO_5', '3 to 5'], ['5_TO_8', '5 to 8'], ['8_TO_12', '8 to 12']];
const FOCUS: [string, string][] = [['FUNCTIONAL', 'Functional: the expected use works'], ['NEGATIVE', 'Negative: wrong input is refused'], ['EDGE', 'Edge: limits and unusual cases']];

export function Hints({ id }: { id: string }) {
  const hints = useCoverage(id).data?.hints;
  if (!hints?.length) return null;
  return (
    <section className="notice" aria-label="Check the wording">
      <strong>Check the wording</strong>
      <ul>
        {hints.map((h, i) => (
          <li key={i}>
            {h.at === 'title' ? 'Title' : h.at === 'description' ? 'Description' : h.at}: {h.message}
          </li>
        ))}
      </ul>
      <p className="small">{hints.some((h) => h.blocking) ? 'Tests cannot be generated until the missing text is filled in.' : 'This is advice. You can go on without changing anything.'}</p>
    </section>
  );
}

function Job({ job, cancel }: { job: GenerationJob; cancel?: () => Promise<unknown> }) {
  const time = useTime();
  return (
    <article className="environment">
      <div className="page-header">
        <h3>
          <Badge value={job.status} /> {job.simulated && <Simulated />} <span className="small">{time(job.createdAt)}, by {job.requestedBy}</span>
        </h3>
        {cancel && running(job) && (
          <Confirm danger action="Cancel generation" title="Cancel this generation?" run={cancel}>
            <p>An answer that still arrives is thrown away.</p>
          </Confirm>
        )}
      </div>
      {job.errorCode && <p>{ERRORS[job.errorCode] ?? `It failed (${label(job.errorCode)}).`}</p>}
      {job.status === 'SUCCEEDED' && (
        <p>
          {job.testCases.length === 0 ? 'No new test: every proposal already exists.' : `${job.testCases.length} ${job.testCases.length === 1 ? 'test waits' : 'tests were proposed'} for review.`}
        </p>
      )}
      {job.refused.length > 0 && (
        <details>
          <summary>{job.refused.length} not saved</summary>
          <ul>
            {job.refused.map((r, i) => (
              <li key={i}>
                {r.title}: {REFUSED[r.reason] ?? label(r.reason)}
              </li>
            ))}
          </ul>
        </details>
      )}
      <p className="small">
        Revision {job.requirementRevision}. {job.simulated ? 'Made by fixed rules. No AI was called and nothing was paid.' : `${job.provider}, ${job.model}. ${job.calls} ${job.calls === 1 ? 'call' : 'calls'}, ${job.inputTokens ?? 'unknown'} input and ${job.outputTokens ?? 'unknown'} output tokens, estimated cost ${job.estimatedCostUsd === null ? 'unknown' : `$${job.estimatedCostUsd}`}.`}
      </p>
    </article>
  );
}

export function RequirementTests({ requirement }: { requirement: Requirement }) {
  const { me } = useSession();
  const client = useQueryClient();
  const { data, error, refetch } = useCoverage(requirement.id);
  const open = running(data?.generations[0]);
  const was = useRef(false);
  useEffect(() => {
    if (was.current && !open) {
      void client.invalidateQueries({ queryKey: ['requirements'] });
      void client.invalidateQueries({ queryKey: ['audit'] });
    }
    was.current = open;
  }, [open, client]);
  if (requirement.status === 'DRAFT' && !data?.tests.length) return null;
  const latest = data?.generations[0];
  return (
    <section className="card pad">
      <div className="page-header">
        <h2>Tests</h2>
        {canTest(me.role) && requirement.project.status !== 'ARCHIVED' && <Button to={`/test-cases/new?requirementId=${requirement.id}&projectId=${requirement.project.id}`}>Write a test</Button>}
      </div>
      <p role="status" className="small">
        {open ? 'Generating tests. This page updates by itself.' : latest ? `Last generation: ${label(latest.status)}.` : ''}
      </p>
      {error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data ? (
        <Loading />
      ) : (
        <>
          <Table caption="Coverage" head={['Criterion', 'Outcome', 'Tests', 'Approved']}>
            {data.criteria.map((c) => (
              <tr key={c.key}>
                <th scope="row">{c.key}</th>
                <td className="wrap">{c.description}</td>
                <td>{c.tests}</td>
                <td>{c.approved}</td>
              </tr>
            ))}
          </Table>
          {data.tests.length > 0 && (
            <Table caption="Linked tests" head={['ID', 'Title', 'Status', 'Source']}>
              {data.tests.map((t) => (
                <tr key={t.id}>
                  <td className="nowrap">{t.displayKey}</td>
                  <th scope="row">
                    <Link to={`/test-cases/${t.id}`}>{t.title}</Link>
                  </th>
                  <td>
                    <Badge value={t.status} /> {t.requirement?.revision !== t.requirement?.currentRevision && <span className="small">for revision {t.requirement?.revision}</span>}
                  </td>
                  <td>{t.simulated ? <Simulated /> : t.source === 'AI' ? 'AI' : 'Written by hand'}</td>
                </tr>
              ))}
            </Table>
          )}
          {data.generations.length > 0 && <h2>Generations</h2>}
          {data.generations.map((job) => (
            <Job
              key={job.id}
              job={job}
              cancel={canTest(me.role) ? () => api(`/generation-jobs/${job.id}/cancel`, 'POST').finally(() => refetch()) : undefined}
            />
          ))}
        </>
      )}
    </section>
  );
}

function Form({ requirement, project, coverage }: { requirement: Requirement; project: Project; coverage: Coverage }) {
  const navigate = useNavigate();
  const client = useQueryClient();
  const time = useTime();
  const environments = project.environments.filter((e) => e.status !== 'DISABLED');
  const [environmentId, setEnvironment] = useState(environments[0]?.id ?? '');
  const [focus, setFocus] = useState(['FUNCTIONAL', 'NEGATIVE']);
  const [scenarioCount, setCount] = useState('5_TO_8');
  const [guidance, setGuidance] = useState('');
  const list = useDiscoveries(environmentId || undefined);
  const discovery = usable(list.data);
  const map = `/projects/${project.id}/environments/${environmentId}/map`;
  const back = `/requirements/${requirement.id}`;
  const { form, errors, problem, busy, submit } = useForm(
    () =>
      api(`${back}/generate-tests`, 'POST', {
        requirementVersion: requirement.revision,
        snapshotId: discovery!.summary.id,
        focus,
        scenarioCount,
        additionalGuidance: guidance,
      }),
    () => {
      void client.invalidateQueries({ queryKey: ['coverage', requirement.id] });
      void navigate(back);
    },
  );
  return (
    <form
      ref={form}
      className="card narrow"
      noValidate
      onSubmit={(e) =>
        void submit(
          e,
          found({
            snapshotId: discovery ? undefined : 'Discover the pages of this environment first.',
            focus: focus.length ? undefined : 'Choose at least one.',
            additionalGuidance: length(guidance, 0, 1500),
          }),
        )
      }
    >
      {coverage.generator.simulated ? (
        <p className="notice">
          <strong>Simulated mode.</strong> No AI is called. Fixed rules make example tests, so you can try the whole review for free.
        </p>
      ) : (
        <p className="notice">
          This request goes to {coverage.generator.provider} ({coverage.generator.model}) and can cost money. It holds the requirement, its criteria, your guidance and the discovered elements. It never holds passwords or test account values.
        </p>
      )}
      <Problem problem={problem} errors={errors} shown={['snapshotId', 'focus', 'scenarioCount', 'additionalGuidance']} />
      <h2>
        {requirement.displayKey}: {requirement.title}
      </h2>
      <ul className="criteria-list">
        {requirement.acceptanceCriteria.map((c) => (
          <li key={c.key}>
            <strong>{c.key}</strong> {c.description}
          </li>
        ))}
      </ul>
      <Hints id={requirement.id} />
      <Field label="Environment" name="snapshotId" errors={errors} required hint="Tests can use only elements that were discovered there.">
        {(p) => (
          <select {...p} value={environmentId} onChange={(e) => setEnvironment(e.target.value)}>
            {environments.length === 0 && <option value="">No active environment</option>}
            {environments.map((e) => (
              <option key={e.id} value={e.id}>
                {label(e.name)}
              </option>
            ))}
          </select>
        )}
      </Field>
      {environmentId && list.data && (
        <p className="small">
          {discovery ? `Discovered ${time(discovery.summary.createdAt)}: ${discovery.summary.elementCount} elements. ` : 'The pages of this environment have not been discovered yet. '}
          <Link to={map}>Application map</Link>
        </p>
      )}
      {discovery?.outdated && <p className="notice">The environment has changed since this discovery. Discover again first, or some elements may no longer fit.</p>}
      <fieldset>
        <legend>Kinds of tests</legend>
        {FOCUS.map(([value, text]) => (
          <label key={value} className="tick">
            <input type="checkbox" checked={focus.includes(value)} onChange={(e) => setFocus(e.target.checked ? [...focus, value] : focus.filter((f) => f !== value))} />
            {text}
          </label>
        ))}
        {errors.focus && <div className="error">{errors.focus}</div>}
      </fieldset>
      <Field label="How many" name="scenarioCount" errors={errors} required>
        {(p) => (
          <select {...p} value={scenarioCount} onChange={(e) => setCount(e.target.value)}>
            {COUNTS.map(([value, text]) => (
              <option key={value} value={value}>
                {text}
              </option>
            ))}
          </select>
        )}
      </Field>
      <Field label="Guidance" name="additionalGuidance" errors={errors} hint="Up to 1,500 characters. Do not type passwords or keys.">
        {(p) => <textarea {...p} rows={4} maxLength={1500} value={guidance} onChange={(e) => setGuidance(e.target.value)} />}
      </Field>
      {coverage.generator.simulated && (
        <details>
          <summary>Try out a problem</summary>
          <p className="small">Write one of these in Guidance to see how it is handled:</p>
          <ul>
            {['rate-limit', 'server-error', 'timeout', 'refused', 'empty', 'malformed', 'invalid-schema', 'repaired', 'unknown-element', 'ambiguous'].map((s) => (
              <li key={s}>
                <code>simulate: {s}</code>
              </li>
            ))}
          </ul>
        </details>
      )}
      <p className="small">You review every test. Nothing is approved or run by itself.</p>
      <div className="actions">
        <Button to={back}>Cancel</Button>
        <button className="primary" aria-disabled={busy || undefined}>
          Generate tests
        </button>
      </div>
    </form>
  );
}

export function GenerateTests() {
  const { id } = useParams();
  const { me } = useSession();
  const requirement = useQuery({ queryKey: ['requirements', id], queryFn: () => api<Requirement>(`/requirements/${id}`) });
  const projectId = requirement.data?.project.id;
  const project = useQuery({ queryKey: ['projects', projectId], queryFn: () => api<Project>(`/projects/${projectId}`), enabled: !!projectId });
  const coverage = useCoverage(id);
  const r = requirement.data;
  const error = requirement.error ?? project.error ?? coverage.error;
  return (
    <>
      <Header title="Generate tests" lead="Proposals for you to review, from the acceptance criteria and the discovered pages." />
      {!canTest(me.role) ? (
        <NoAccess />
      ) : error ? (
        <Failure error={error} retry={() => void Promise.all([requirement.refetch(), project.refetch(), coverage.refetch()])} />
      ) : !r || !project.data || !coverage.data ? (
        <Loading />
      ) : r.status === 'DRAFT' || r.project.status === 'ARCHIVED' ? (
        <p className="card empty">{r.status === 'DRAFT' ? 'Mark this requirement ready first.' : 'This project is archived and read-only.'}</p>
      ) : (
        <Form requirement={r} project={project.data} coverage={coverage.data} />
      )}
    </>
  );
}
