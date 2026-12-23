import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useState, type ReactNode } from 'react';
import { Link, useParams } from 'react-router';
import { api, type Analysis, type EvidenceItem, type FailureCategory, type Investigation, type InvestigationDetail as Detail, type InvestigationPage, type Paged, type Project, type TestRunDetail } from '../api';
import { canWrite, useSession, useTime } from '../session';
import { Badge, Button, Choice, Confirm, Failure, Field, found, Header, label, length, Loading, Pages, Problem, Search, Table, useFilters, useForm } from '../ui';
import { Activity } from './Activity';
import { ERRORS, Simulated } from './Generation';

const STATUSES = ['PENDING_CLASSIFICATION', 'CLASSIFIED', 'ANALYSIS_PENDING', 'READY_FOR_REVIEW', 'REVIEWED', 'DISMISSED', 'FAILED'];
export const CATEGORIES: FailureCategory[] = ['APPLICATION_BUG', 'TEST_SCRIPT_ERROR', 'ENVIRONMENT_FAILURE', 'NETWORK_FAILURE', 'UNKNOWN'];
const working = (i: Investigation) => ['PENDING_CLASSIFICATION', 'CLASSIFIED', 'ANALYSIS_PENDING'].includes(i.status);
const SOURCES: Record<EvidenceItem['source'], string> = {
  PERSON: 'Written by a person',
  BROWSER: 'Recorded by the browser',
  RELEASEGUARD: 'Worked out by ReleaseGuard',
  MODEL: 'Suggested by the classification model',
};
const REASONS: Record<string, string> = {
  ...ERRORS,
  AI_TIMEOUT: 'The AI provider took too long. Try again.',
  AI_REFUSED: 'The AI declined to answer.',
  AI_CUT_OFF: 'The answer was cut off at the size limit. Try again.',
  AI_INVALID_ANSWER: 'The answer was rejected: it broke the format or named evidence that does not exist. Nothing of it was kept.',
  PROMPT_TOO_LARGE: 'There is more evidence than one request may hold.',
  PROMPT_HAS_SECRET: 'Not sent: the test or its requirement looks like it holds a password or key. Remove it there and try again.',
};

export function Investigations() {
  const time = useTime();
  const filters = useFilters(['q', 'status', 'category', 'projectId', 'resultId', 'from', 'to', 'minScore', 'maxScore']);
  const projects = useQuery({ queryKey: ['projects', 'options', ''], queryFn: () => api<Paged<Project>>('/projects?size=100&sort=name') });
  const { data, error, refetch } = useQuery({
    queryKey: ['investigations', 'list', filters.query],
    queryFn: () => api<InvestigationPage>(`/investigations?${filters.query}`),
    placeholderData: keepPreviousData,
    refetchInterval: (q) => (q.state.data?.items.some(working) ? 3000 : false),
  });
  return (
    <>
      <Header title="AI investigations" lead="What the AI thinks may be behind a failure. A cause counts as confirmed only when a person says so." />
      {data && (
        <ul className="metrics" aria-label="Investigations">
          {([['Awaiting review', data.counts.awaitingReview], ['Application bug', data.counts.applicationBug], ['Test script error', data.counts.testScriptError], ['Environment or network', data.counts.environmentOrNetwork], ['Unknown', data.counts.unknown]] as const).map(([name, count]) => (
            <li key={name}>
              <strong>{count}</strong> {name}
            </li>
          ))}
        </ul>
      )}
      <div className="filters">
        <Search filters={filters} text="Search investigation, run, test or project" />
        <Choice filters={filters} name="projectId" text="Project" options={projects.data?.items.map((p) => [p.id, p.name]) ?? []} />
        <Choice filters={filters} name="status" text="Status" options={STATUSES.map((s) => [s, label(s)])} />
        <Choice filters={filters} name="category" text="Model suggestion" options={CATEGORIES.map((s) => [s, label(s)])} />
        {(['minScore', 'maxScore'] as const).map((name) => (
          <label key={name} className="choice">
            {name === 'minScore' ? 'Score from' : 'Score to'}
            <input type="number" min={0} max={1} step={0.05} value={filters.get(name)} onChange={(e) => filters.set(name, e.target.value)} />
          </label>
        ))}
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
          <h2>{filters.active ? 'No matching investigations' : 'No investigations yet'}</h2>
          <p>{filters.active ? 'Try a different search or filter.' : 'Open a failed test in a run and choose “Investigate with AI”.'}</p>
          {filters.active && (
            <button type="button" onClick={filters.clear}>
              Clear filters
            </button>
          )}
        </section>
      ) : (
        <>
          <Table caption="Investigations" head={['Investigation', 'Test', 'Run', 'Model suggests', 'AI suggests', 'Status', 'Created']}>
            {data.items.map((i) => (
              <tr key={i.id}>
                <th scope="row">
                  <Link to={`/investigations/${i.id}`}>{i.displayKey}</Link>
                </th>
                <td className="wrap">
                  {i.test.displayKey}: {i.test.title}
                </td>
                <td>
                  <Link to={`/executions/${i.run.id}`}>{i.run.displayKey}</Link>
                </td>
                <td>
                  {i.modelCategory ? label(i.modelCategory) : '–'}
                  {i.modelScore !== null && <span className="small"> score {i.modelScore.toFixed(2)}</span>}
                </td>
                <td>{i.outcome === 'INSUFFICIENT_EVIDENCE' ? 'Not enough evidence' : i.probableCategory ? label(i.probableCategory) : '–'}</td>
                <td>
                  <Badge value={i.status} />
                  {i.decision?.causeConfirmed && <div className="small">Cause confirmed</div>}
                </td>
                <td className="nowrap">{time(i.createdAt)}</td>
              </tr>
            ))}
          </Table>
          <Pages of="investigations" data={data} go={(page) => filters.set('page', page ? String(page) : '')} />
        </>
      )}
    </>
  );
}

const Cites = ({ ids }: { ids: string[] }) => (
  <span className="cites">
    {ids.map((id) => (
      <a key={id} href={`#${id}`} aria-label={`Evidence ${id}`}>
        {id}
      </a>
    ))}
  </span>
);

const Kind = ({ of, who, title, children }: { of: string; who: string; title: ReactNode; children: ReactNode }) => (
  <section className={`card pad kind ${of}`} aria-label={who}>
    <p className="small">{who}</p>
    <h2>{title}</h2>
    {children}
  </section>
);

export function InvestigationDetail() {
  const { id = '' } = useParams();
  const { me } = useSession();
  const time = useTime();
  const client = useQueryClient();
  const { data, error, refetch } = useQuery({
    queryKey: ['investigations', id],
    queryFn: () => api<Detail>(`/investigations/${id}`),
    refetchInterval: (q) => (q.state.data && working(q.state.data.summary) ? 1500 : false),
  });
  const status = data?.summary.status;
  useEffect(() => {
    void client.invalidateQueries({ queryKey: ['audit'] });
  }, [status, client]);
  const runId = data?.summary.run.id;
  const run = useQuery({ queryKey: ['test-runs', runId], queryFn: () => api<TestRunDetail>(`/test-runs/${runId}`), enabled: !!runId && canWrite(me.role) });
  if (error) return <Failure error={error} retry={() => void refetch()} />;
  if (!data) return <Loading />;
  const { summary: i, recorded: r, analysis } = data;
  const may = canWrite(me.role);
  const changed = () => {
    for (const key of ['investigations', 'test-runs', 'audit']) void client.invalidateQueries({ queryKey: [key] });
  };
  const again = run.data?.cases.find((c) => c.resultId === i.resultId);
  return (
    <>
      <Header title={i.displayKey} lead={`${i.test.displayKey}: ${i.test.title}`}>
        {may && again && <Button to={`/executions/new?${new URLSearchParams({ projectId: i.project.id, environmentId: run.data!.summary.environment.id, test: again.testCaseVersionId })}`}>Run this test again</Button>}
        {may && i.status === 'FAILED' && (
          <Confirm action="Try again" title={`Ask the AI again about ${i.displayKey}?`} run={() => api(`/investigations/${id}/retry`, 'POST').then(changed)}>
            <p>The evidence is collected anew. This counts towards the limit of AI requests.</p>
          </Confirm>
        )}
        {may && i.status === 'REVIEWED' && !data.bug && (
          <Button to={`/bugs/new?investigationId=${id}`} primary>
            Create bug report
          </Button>
        )}
      </Header>
      <p role="status" className={working(i) || i.status === 'FAILED' ? 'notice' : 'hidden'}>
        {i.status === 'PENDING_CLASSIFICATION'
          ? 'Waiting for the suggestion of the classification model. If none comes within about 10 minutes, the AI starts without it.'
          : working(i)
            ? 'The AI is looking at the evidence. This page updates by itself.'
            : i.status === 'FAILED'
              ? `No answer. ${REASONS[i.errorCode ?? ''] ?? `Reason: ${i.errorCode}.`}`
              : label(i.status)}
      </p>
      <Kind of="recorded" who="Recorded facts" title="What happened">
        <dl>
          <dt>Result</dt>
          <dd>
            <Badge value={r.resultStatus} /> after {r.attempts} {r.attempts === 1 ? 'try' : 'tries'}
          </dd>
          {r.failureSummary && (
            <>
              <dt>Observed</dt>
              <dd>{r.failureSummary}</dd>
            </>
          )}
          <dt>Run</dt>
          <dd>
            <Link to={`/executions/${i.run.id}`}>{i.run.displayKey}</Link>, try {i.attempt}, {label(r.environment)}, {label(r.browser)}
          </dd>
          <dt>Test</dt>
          <dd>
            <Link to={`/test-cases/${i.test.id}`}>{i.test.displayKey}</Link>, version {i.test.versionNumber}, in {i.project.name}
          </dd>
        </dl>
      </Kind>
      <Kind of="model" who="Suggestion of the classification model" title={i.modelCategory ? label(i.modelCategory) : 'No suggestion'}>
        <p>
          {i.modelCategory === null
            ? working(i)
              ? 'Not there yet.'
              : 'No classification was available.'
            : i.modelCategory === 'UNKNOWN' || i.modelScore === null
              ? 'The evidence was not clear enough for the model.'
              : `Model score ${i.modelScore.toFixed(2)}, which is not a probability. A suggestion, not a finding.`}
        </p>
      </Kind>
      {analysis && <Ai data={data} analysis={analysis} />}
      {(i.decision || i.status === 'READY_FOR_REVIEW' || i.status === 'FAILED') && (
        <Kind
          of="person"
          who="Decision of a person"
          title={!i.decision ? 'Not decided yet' : i.decision.dismissReason ? 'Dismissed' : i.decision.causeConfirmed ? `Cause confirmed: ${label(i.decision.category!)}` : 'Reviewed. The cause is not confirmed'}
        >
          {i.decision ? (
            <>
              <p className="story">{i.decision.dismissReason ?? i.decision.conclusion ?? 'No conclusion was written.'}</p>
              <p className="small">
                {i.decision.by}, {time(i.decision.at)}
              </p>
              {data.bug && (
                <p>
                  Bug report: <Link to={`/bugs/${data.bug.id}`}>{data.bug.displayKey}</Link>
                </p>
              )}
            </>
          ) : may ? (
            <Decide i={i} suggested={analysis?.probableCategory} done={changed} />
          ) : (
            <p>Somebody with write access has to review this.</p>
          )}
        </Kind>
      )}
      {data.evidence.length > 0 && (
        <section className="card pad">
          <h2>Evidence</h2>
          <p className="small">This is the complete list the AI was given, word for word. It had no pictures, no browser and no access to the application.</p>
          <ul className="evidence">
            {data.evidence.map((e) => (
              <li key={e.id} id={e.id} tabIndex={-1}>
                <strong>{e.id}</strong>
                <div>
                  <p>{e.text}</p>
                  <p className="small">
                    {SOURCES[e.source]}
                    {e.artifactId && (
                      <>
                        {', '}
                        <a href={`/api/v1/artifacts/${e.artifactId}/download`} download>
                          download the file<span className="hidden"> of {e.id}</span>
                        </a>
                      </>
                    )}
                  </p>
                </div>
              </li>
            ))}
          </ul>
        </section>
      )}
      <Activity filter={`entityId=${id}`} />
    </>
  );
}

function Ai({ data: { summary: i, use }, analysis: a }: { data: Detail; analysis: Analysis }) {
  return (
    <Kind of="ai" who="Hypotheses of the AI, not confirmed" title={a.outcome === 'INSUFFICIENT_EVIDENCE' ? 'The evidence is not enough to name a cause' : `Possibly: ${label(a.probableCategory)}`}>
      {i.simulated && (
        <p>
          <Simulated /> No real AI was asked. Fixed rules wrote this from the same evidence.
        </p>
      )}
      <p className="story">
        {a.summary} <Cites ids={a.summaryEvidenceIds} />
      </p>
      {a.hypotheses.map((h, n) => (
        <article key={n} className="hypothesis" aria-label={`Hypothesis ${n + 1}`}>
          <h3>
            Hypothesis {n + 1} <span className="small">The AI rates its support as {h.confidenceLabel.toLowerCase()}</span>
          </h3>
          <p className="story">{h.text}</p>
          <dl>
            <dt>Speaks for it</dt>
            <dd>
              <Cites ids={h.supportingEvidenceIds} />
            </dd>
            <dt>Speaks against it</dt>
            <dd>{h.contradictingEvidenceIds.length ? <Cites ids={h.contradictingEvidenceIds} /> : 'Nothing named'}</dd>
            {h.unknowns.length > 0 && (
              <>
                <dt>Not known</dt>
                <dd>{h.unknowns.join(' ')}</dd>
              </>
            )}
          </dl>
        </article>
      ))}
      <h3>Facts the AI relied on</h3>
      <ul>
        {a.observedFacts.map((f, n) => (
          <li key={n} className="wrap">
            {f.text} <Cites ids={f.evidenceIds} />
          </li>
        ))}
      </ul>
      {a.recommendedChecks.length > 0 && (
        <>
          <h3>What to check next</h3>
          <ul>
            {a.recommendedChecks.map((c) => (
              <li key={c} className="wrap">
                {c}
              </li>
            ))}
          </ul>
        </>
      )}
      <h3>Limits of this analysis</h3>
      <ul>
        {a.limitations.map((c) => (
          <li key={c} className="wrap">
            {c}
          </li>
        ))}
      </ul>
      {a.draftBug && (
        <details>
          <summary>Draft of a bug report: {a.draftBug.title}</summary>
          <p className="small">Only a draft. Nothing is filed before a person has reviewed this investigation and sent the form.</p>
          <dl>
            <dt>Observed</dt>
            <dd>{a.draftBug.observedBehaviour}</dd>
            <dt>Expected</dt>
            <dd>{a.draftBug.expectedBehaviour}</dd>
            <dt>Evidence</dt>
            <dd>
              <Cites ids={a.draftBug.evidenceIds} />
            </dd>
          </dl>
        </details>
      )}
      <p className="small">
        {i.simulated ? 'Simulated' : `${use.provider} ${use.model}`}, instructions {use.promptVersion}, {use.calls} {use.calls === 1 ? 'request' : 'requests'}
        {use.inputTokens !== null && `, ${use.inputTokens} tokens in and ${use.outputTokens ?? 0} out`}
        {use.estimatedCostUsd !== null && `, about $${use.estimatedCostUsd.toFixed(4)}`}
      </p>
    </Kind>
  );
}

function Decide({ i, suggested, done }: { i: Investigation; suggested?: FailureCategory; done: () => void }) {
  const ready = i.status === 'READY_FOR_REVIEW';
  const [choice, setChoice] = useState(ready ? '' : 'dismiss');
  const [category, setCategory] = useState('');
  const [text, setText] = useState('');
  const { form, errors, problem, busy, submit } = useForm(
    () =>
      choice === 'dismiss'
        ? api(`/investigations/${i.id}/dismiss`, 'POST', { version: i.version, reason: text })
        : api(`/investigations/${i.id}/review`, 'POST', { version: i.version, causeConfirmed: choice === 'confirm', category: choice === 'confirm' ? category : null, conclusion: text.trim() || null }),
    done,
  );
  const name = choice === 'dismiss' ? 'reason' : 'conclusion';
  return (
    <form
      ref={form}
      noValidate
      onSubmit={(e) =>
        void submit(
          e,
          found({
            choice: choice ? undefined : 'Choose one.',
            category: choice === 'confirm' && !category ? 'Choose the cause.' : undefined,
            [name]: length(text, choice === 'confirm' || choice === 'dismiss' ? 10 : 0, choice === 'dismiss' ? 500 : 2000),
          }),
        )
      }
    >
      <Problem problem={problem} errors={errors} shown={['category', name]} reload={done} />
      {ready && (
        <fieldset>
          <legend>Your decision</legend>
          {([['confirm', 'I know the cause and confirm it'], ['open', 'Reviewed, but the cause stays open'], ['dismiss', 'Dismiss: this investigation does not help']] as const).map(([value, shown]) => (
            <label key={value} className="tick">
              <input type="radio" name="choice" value={value} checked={choice === value} onChange={() => setChoice(value)} /> {shown}
            </label>
          ))}
          {errors.choice && (
            <p className="problem" role="alert" tabIndex={-1}>
              {errors.choice}
            </p>
          )}
        </fieldset>
      )}
      {choice === 'confirm' && (
        <Field label="Confirmed cause" name="category" errors={errors} required hint={suggested && suggested !== 'UNKNOWN' ? `The AI suggested: ${label(suggested)}. Choose what you found.` : undefined}>
          {(p) => (
            <select {...p} value={category} onChange={(e) => setCategory(e.target.value)}>
              <option value="">Choose</option>
              {CATEGORIES.filter((c) => c !== 'UNKNOWN').map((c) => (
                <option key={c} value={c}>
                  {label(c)}
                </option>
              ))}
            </select>
          )}
        </Field>
      )}
      {choice && (
        <Field
          label={choice === 'dismiss' ? 'Reason' : 'Conclusion'}
          name={name}
          errors={errors}
          required={choice !== 'open'}
          hint={choice === 'confirm' ? 'In your own words: what is the cause, and how do you know? At least 10 characters.' : choice === 'dismiss' ? '10 to 500 characters.' : undefined}
        >
          {(p) => <textarea {...p} rows={3} value={text} onChange={(e) => setText(e.target.value)} />}
        </Field>
      )}
      <div className="actions">
        <button className="primary" aria-disabled={busy || undefined}>
          {choice === 'dismiss' ? 'Dismiss' : 'Save decision'}
        </button>
      </div>
    </form>
  );
}
