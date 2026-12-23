import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState, type ReactNode } from 'react';
import { NavLink, useNavigate } from 'react-router';
import { api, type Member, type Role, type Workspace } from '../api';
import { canManage, canWrite, useSession, useTime } from '../session';
import { Badge, Confirm, Failure, Field, found, Header, label, length, Loading, NoAccess, Problem, Table, useForm } from '../ui';
import { Activity } from './Activity';
import { PasswordForm } from './SignIn';

const ROLES: Role[] = ['ADMIN', 'QA_LEAD', 'QA_ENGINEER', 'DEVELOPER', 'VIEWER'];

function Tabs({ children }: { children: ReactNode }) {
  const { me } = useSession();
  return (
    <>
      <Header title="Settings" lead="Environments are edited on each project. The AI provider is set in the file .env." />
      <nav className="tabs" aria-label="Settings">
        <NavLink to="/settings" end>
          General
        </NavLink>
        {canManage(me.role) && <NavLink to="/settings/members">Members</NavLink>}
        {canWrite(me.role) && <NavLink to="/settings/audit">Audit trail</NavLink>}
      </nav>
      {children}
    </>
  );
}

function General({ settings, reload }: { settings: Workspace; reload: () => void }) {
  const { me } = useSession();
  const client = useQueryClient();
  const admin = me.role === 'ADMIN';
  const [name, setName] = useState(settings.name);
  const [timezone, setTimezone] = useState(settings.timezone);
  const [run, setRun] = useState(String(settings.runTimeoutMinutes));
  const [step, setStep] = useState(String(settings.stepTimeoutSeconds));
  const [saved, setSaved] = useState(false);
  const { form, errors, problem, busy, submit } = useForm(
    () => api<Workspace>('/settings/workspace', 'PATCH', { name, timezone, runTimeoutMinutes: Number(run), stepTimeoutSeconds: Number(step), version: settings.version }),
    (workspace) => {
      setSaved(true);
      client.setQueryData(['settings'], workspace);
      void client.invalidateQueries({ queryKey: ['me'] });
    },
  );
  const whole = (value: string, max: number) => (/^\d{1,3}$/.test(value.trim()) && Number(value) >= 1 && Number(value) <= max ? undefined : `Use a whole number from 1 to ${max}.`);
  const check = () => found({ name: length(name, 3, 80), runTimeoutMinutes: whole(run, 30), stepTimeoutSeconds: whole(step, 60) });
  const zones = [...new Set([settings.timezone, 'UTC', ...Intl.supportedValuesOf('timeZone')])].sort();
  return (
    <form
      ref={form}
      className="card narrow"
      noValidate
      onSubmit={(e) => {
        setSaved(false);
        void submit(e, check());
      }}
    >
      {!admin && <p className="notice">Only an administrator can change these.</p>}
      <Problem problem={problem} errors={errors} reload={reload} shown={['name', 'timezone', 'runTimeoutMinutes', 'stepTimeoutSeconds']} />
      <fieldset disabled={!admin} className="plain">
        <Field label="Workspace name" name="name" errors={errors} required>
          {(p) => <input {...p} maxLength={80} value={name} onChange={(e) => setName(e.target.value)} />}
        </Field>
        <Field label="Time zone" name="timezone" errors={errors} required hint="Times are stored in UTC and shown in this zone.">
          {(p) => (
            <select {...p} value={timezone} onChange={(e) => setTimezone(e.target.value)}>
              {zones.map((z) => (
                <option key={z}>{z}</option>
              ))}
            </select>
          )}
        </Field>
        <Field label="Run time limit, in minutes" name="runTimeoutMinutes" errors={errors} required hint="1 to 30. Suggested for every new test run.">
          {(p) => <input {...p} inputMode="numeric" value={run} onChange={(e) => setRun(e.target.value)} />}
        </Field>
        <Field label="Step time limit, in seconds" name="stepTimeoutSeconds" errors={errors} required hint="1 to 60. Suggested for every new test run.">
          {(p) => <input {...p} inputMode="numeric" value={step} onChange={(e) => setStep(e.target.value)} />}
        </Field>
        <p className="small">Browser: Chromium, the only one in this version.</p>
      </fieldset>
      {admin && (
        <div className="actions">
          <span role="status">{saved && 'Saved.'}</span>
          <button className="primary" aria-disabled={busy || undefined}>
            Save settings
          </button>
        </div>
      )}
    </form>
  );
}

export function GeneralSettings() {
  const { data, error, refetch } = useQuery({ queryKey: ['settings'], queryFn: () => api<Workspace>('/settings/workspace') });
  return <Tabs>{error ? <Failure error={error} retry={() => void refetch()} /> : !data ? <Loading /> : <General key={data.id} settings={data} reload={() => window.location.reload()} />}</Tabs>;
}

function RoleSelect({ member, change }: { member: Member; change: (body: object) => Promise<unknown> }) {
  const [role, setRole] = useState(member.role);
  return (
    <span className="inline">
      <select aria-label={`Role of ${member.displayName}`} value={role} onChange={(e) => setRole(e.target.value as Role)}>
        {ROLES.map((r) => (
          <option key={r} value={r}>
            {label(r)}
          </option>
        ))}
      </select>
      {role !== member.role && (
        <Confirm action="Change role" title={`Make ${member.displayName} ${label(role)}?`} run={() => change({ role })}>
          <p>This takes effect at once.</p>
        </Confirm>
      )}
    </span>
  );
}

function AddMember({ added }: { added: (member: Member) => void }) {
  const { workspace } = useSession();
  const [email, setEmail] = useState('');
  const [displayName, setName] = useState('');
  const [role, setRole] = useState<Role>('QA_ENGINEER');
  const { form, errors, problem, busy, submit } = useForm(
    () => api<Member>(`/workspaces/${workspace.id}/members`, 'POST', { email, displayName, role }),
    (member) => {
      setEmail('');
      setName('');
      added(member);
    },
  );
  const check = () =>
    found({
      email: /^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email.trim()) ? undefined : 'Enter a valid email address.',
      displayName: length(displayName, 1, 120),
    });
  return (
    <form ref={form} className="card narrow" noValidate onSubmit={(e) => void submit(e, check())}>
      <h2>Add a member</h2>
      <p className="hint">ReleaseGuard sends no email. You get a temporary password to pass on yourself.</p>
      <Problem problem={problem} errors={errors} shown={['email', 'displayName', 'role']} />
      <Field label="Email" name="email" errors={errors} required>
        {(p) => <input {...p} type="email" autoComplete="off" maxLength={254} value={email} onChange={(e) => setEmail(e.target.value)} />}
      </Field>
      <Field label="Name" name="displayName" errors={errors} required>
        {(p) => <input {...p} autoComplete="off" maxLength={120} value={displayName} onChange={(e) => setName(e.target.value)} />}
      </Field>
      <Field label="Role" name="role" errors={errors} required>
        {(p) => (
          <select {...p} value={role} onChange={(e) => setRole(e.target.value as Role)}>
            {ROLES.map((r) => (
              <option key={r} value={r}>
                {label(r)}
              </option>
            ))}
          </select>
        )}
      </Field>
      <button className="primary" aria-disabled={busy || undefined}>
        Add member
      </button>
    </form>
  );
}

export function MemberSettings() {
  const { me, workspace } = useSession();
  const time = useTime();
  const client = useQueryClient();
  const admin = me.role === 'ADMIN';
  const [fresh, setFresh] = useState<Member | null>(null);
  const { data, error, refetch } = useQuery({
    queryKey: ['members'],
    queryFn: () => api<Member[]>(`/workspaces/${workspace.id}/members`),
    enabled: canManage(me.role),
  });
  const show = (member: Member) => {
    setFresh(member);
    void client.invalidateQueries({ queryKey: ['members'] });
    if (member.userId === me.user.id) void client.invalidateQueries({ queryKey: ['me'] });
  };
  const change = (member: Member) => async (body: object) => show(await api<Member>(`/workspaces/${workspace.id}/members/${member.id}`, 'PATCH', body));
  return (
    <Tabs>
      {!canManage(me.role) ? (
        <NoAccess />
      ) : error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data ? (
        <Loading />
      ) : (
        <>
          <div role="status">
            {fresh && (
              <div className="notice">
                {fresh.temporaryPassword ? (
                  <>
                    Temporary password for {fresh.email}: <code>{fresh.temporaryPassword}</code>
                    <br />
                    Pass it on privately. It is shown only once and must be replaced at first sign-in.{' '}
                    <button type="button" onClick={() => setFresh(null)}>
                      Hide
                    </button>
                  </>
                ) : (
                  `${fresh.displayName} is saved.`
                )}
              </div>
            )}
          </div>
          <Table caption="Members" head={['Name', 'Role', 'Status', 'Last sign-in', ...(admin ? ['Actions'] : [])]}>
            {data.map((m) => (
              <tr key={m.id}>
                <th scope="row">
                  {m.displayName}
                  <div className="small">{m.email}</div>
                </th>
                <td>{admin ? <RoleSelect key={m.role} member={m} change={change(m)} /> : label(m.role)}</td>
                <td>
                  <Badge value={m.status} />
                  {m.passwordPending && <div className="small">Has a temporary password</div>}
                </td>
                <td>{m.lastLoginAt ? time(m.lastLoginAt) : 'Never'}</td>
                {admin && (
                  <td>
                    <span className="inline">
                      {m.userId !== me.user.id && (
                        <Confirm action="Reset password" title={`Reset the password of ${m.displayName}?`} run={() => change(m)({ resetPassword: true })}>
                          <p>They are signed out everywhere and get a new temporary password.</p>
                        </Confirm>
                      )}
                      {m.status === 'ACTIVE' ? (
                        <Confirm danger action="Remove access" title={`Remove access for ${m.displayName}?`} run={() => change(m)({ status: 'REVOKED' })}>
                          <p>They can no longer open this workspace. Their past work stays.</p>
                        </Confirm>
                      ) : (
                        <Confirm action="Give access back" title={`Give access back to ${m.displayName}?`} run={() => change(m)({ status: 'ACTIVE' })}>
                          <p>They can sign in again as {label(m.role)}.</p>
                        </Confirm>
                      )}
                    </span>
                  </td>
                )}
              </tr>
            ))}
          </Table>
          {admin && <AddMember added={show} />}
        </>
      )}
    </Tabs>
  );
}

export function AuditSettings() {
  const { me } = useSession();
  return <Tabs>{canWrite(me.role) ? <Activity /> : <NoAccess />}</Tabs>;
}

export function ChangePassword() {
  const { begin } = useSession();
  const navigate = useNavigate();
  return <PasswordForm begin={begin} saved={() => void navigate('/')} />;
}
