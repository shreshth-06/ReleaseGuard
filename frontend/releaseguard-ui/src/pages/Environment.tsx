import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate, useParams } from 'react-router';
import { api, type Environment, type Errors, type Project } from '../api';
import { canManage, useSession } from '../session';
import { Button, Failure, Field, found, Header, label, length, Loading, NoAccess, Problem, useForm } from '../ui';

export interface EnvironmentDraft {
  name: Environment['name'];
  baseUrl: string;
  routes: string;
  healthCheckPath: string;
  refs: string;
}
export const emptyEnvironment: EnvironmentDraft = { name: 'QA', baseUrl: '', routes: '', healthCheckPath: '', refs: '' };
export const environmentFields = ['name', 'baseUrl', 'allowedRoutePrefixes', 'healthCheckPath', 'credentialRefs'];

const lines = (text: string) => text.split('\n').map((l) => l.trim()).filter(Boolean);
const REF = /^([A-Z][A-Z0-9_]{1,63})\s*=\s*(env:RG_[A-Z0-9_]{1,60})$/;
const badPath = (path: string) =>
  !/^\/[A-Za-z0-9/_.~-]*$/.test(path) || path.includes('//') || path.split('/').some((part) => part === '.' || part.includes('..'));

export function checkEnvironment(draft: EnvironmentDraft, prefix = ''): Errors {
  const routes = lines(draft.routes);
  const path = 'Start with / and use letters, numbers, /, -, _, . and ~ only.';
  return found({
    [`${prefix}baseUrl`]:
      length(draft.baseUrl, 1, 300) ?? (/^https?:\/\//i.test(draft.baseUrl.trim()) ? undefined : 'Use an address that starts with http:// or https://.'),
    [`${prefix}allowedRoutePrefixes`]: !routes.length
      ? 'Add at least one route, such as /products.'
      : routes.length > 20
        ? 'Use at most 20 routes.'
        : routes.some(badPath)
          ? path
          : undefined,
    [`${prefix}healthCheckPath`]: draft.healthCheckPath.trim() && badPath(draft.healthCheckPath.trim()) ? path : undefined,
    // Shreshth :: Never repeat the text: it may be a real password pasted by mistake.
    [`${prefix}credentialRefs`]: lines(draft.refs).every((l) => REF.test(l))
      ? undefined
      : 'Write each line like QA_PASSWORD=env:RG_QA_PASSWORD. Never enter the password itself.',
  });
}

export const environmentBody = (draft: EnvironmentDraft) => ({
  baseUrl: draft.baseUrl.trim(),
  allowedRoutePrefixes: lines(draft.routes),
  healthCheckPath: draft.healthCheckPath.trim(),
  credentialRefs: Object.fromEntries(lines(draft.refs).map((l) => REF.exec(l)!.slice(1, 3))),
});

const draftOf = (e: Environment): EnvironmentDraft => ({
  name: e.name,
  baseUrl: e.baseUrl ?? '',
  routes: e.allowedRoutePrefixes.join('\n'),
  healthCheckPath: e.healthCheckPath ?? '',
  refs: Object.entries(e.credentialRefs ?? {}).map(([name, ref]) => `${name}=${ref}`).join('\n'),
});

export function EnvironmentFields({ draft, change, errors, prefix = '', taken = [], fixedName }: {
  draft: EnvironmentDraft;
  change: (draft: EnvironmentDraft) => void;
  errors: Errors;
  prefix?: string;
  taken?: string[];
  fixedName?: boolean;
}) {
  const set = (part: Partial<EnvironmentDraft>) => change({ ...draft, ...part });
  return (
    <>
      <Field label="Environment" name={`${prefix}name`} errors={errors} required hint="Production is not available in this version.">
        {(p) => (
          <select {...p} value={draft.name} disabled={fixedName} onChange={(e) => set({ name: e.target.value as Environment['name'] })}>
            {(['DEVELOPMENT', 'QA', 'STAGING'] as const).filter((n) => !taken.includes(n)).map((n) => (
              <option key={n} value={n}>
                {label(n)}
              </option>
            ))}
          </select>
        )}
      </Field>
      <Field label="Base URL" name={`${prefix}baseUrl`} errors={errors} required hint="Only addresses approved for this installation are accepted, such as http://buggyshop:3001.">
        {(p) => <input {...p} type="url" maxLength={300} value={draft.baseUrl} onChange={(e) => set({ baseUrl: e.target.value })} />}
      </Field>
      <Field label="Allowed routes" name={`${prefix}allowedRoutePrefixes`} errors={errors} required hint="One per line, up to 20. Tests may open these paths and anything below them.">
        {(p) => <textarea {...p} rows={5} value={draft.routes} onChange={(e) => set({ routes: e.target.value })} />}
      </Field>
      <Field label="Health check path" name={`${prefix}healthCheckPath`} errors={errors} hint="One exact path, such as /health.">
        {(p) => <input {...p} maxLength={500} value={draft.healthCheckPath} onChange={(e) => set({ healthCheckPath: e.target.value })} />}
      </Field>
      <Field
        label="Test account references"
        name={`${prefix}credentialRefs`}
        errors={errors}
        hint="One per line, such as QA_PASSWORD=env:RG_QA_PASSWORD. Names only: the real values stay on the server and are never shown or sent to AI."
      >
        {(p) => <textarea {...p} rows={3} spellCheck={false} autoComplete="off" value={draft.refs} onChange={(e) => set({ refs: e.target.value })} />}
      </Field>
      <p className="small">Browser: Chromium, the only one in this version.</p>
    </>
  );
}

function Form({ project, environment, reload }: { project: Project; environment?: Environment; reload: () => void }) {
  const navigate = useNavigate();
  const client = useQueryClient();
  const taken = environment ? [] : project.environments.map((e) => e.name);
  const free = (['QA', 'DEVELOPMENT', 'STAGING'] as const).find((n) => !taken.includes(n));
  const [draft, setDraft] = useState(() => (environment ? draftOf(environment) : { ...emptyEnvironment, name: free ?? 'QA' }));
  const [active, setActive] = useState(environment?.status !== 'DISABLED');
  const back = `/projects/${project.id}`;
  const { form, errors, problem, busy, submit } = useForm(
    () =>
      environment
        ? api(`/environments/${environment.id}`, 'PATCH', {
            ...environmentBody(draft),
            ...((environment.status !== 'DISABLED') !== active && { status: active ? 'ACTIVE' : 'DISABLED' }),
            version: environment.version,
          })
        : api(`/projects/${project.id}/environments`, 'POST', { name: draft.name, browser: 'CHROMIUM', ...environmentBody(draft) }),
    () => {
      void client.invalidateQueries({ queryKey: ['projects'] });
      void navigate(back);
    },
  );
  if (!environment && !free) return <p className="card empty">This project already has every environment.</p>;
  return (
    <form ref={form} className="card narrow" noValidate onSubmit={(e) => void submit(e, checkEnvironment(draft))}>
      <Problem problem={problem} errors={errors} shown={environmentFields} reload={reload} />
      <EnvironmentFields draft={draft} change={setDraft} errors={errors} taken={taken} fixedName={!!environment} />
      {environment && (
        <label className="tick">
          <input type="checkbox" checked={active} onChange={(e) => setActive(e.target.checked)} /> Active: tests may use this environment
        </label>
      )}
      <div className="actions">
        <Button to={back}>Cancel</Button>
        <button className="primary" aria-disabled={busy || undefined}>
          Save environment
        </button>
      </div>
    </form>
  );
}

export function EnvironmentForm() {
  const { id, environmentId } = useParams();
  const { me } = useSession();
  const { data, error, refetch, isFetching } = useQuery({ queryKey: ['projects', id], queryFn: () => api<Project>(`/projects/${id}`) });
  const environment = data?.environments.find((e) => e.id === environmentId);
  const title = environmentId ? 'Edit environment' : 'Add environment';
  return (
    <>
      <Header title={title} lead={data?.name} />
      {!canManage(me.role) ? (
        <NoAccess />
      ) : error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data || (isFetching && !environment && environmentId) ? (
        <Loading />
      ) : environmentId && !environment ? (
        <p className="card empty">This environment was not found.</p>
      ) : data.status === 'ARCHIVED' ? (
        <p className="card empty">This project is archived and read-only. Restore it first.</p>
      ) : (
        <Form key={environment?.version} project={data} environment={environment} reload={() => void refetch()} />
      )}
    </>
  );
}
