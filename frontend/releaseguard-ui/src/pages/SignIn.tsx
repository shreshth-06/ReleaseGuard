import { useState } from 'react';
import { api, type Me } from '../api';
import { Field, found, Header, length, Problem, useForm } from '../ui';

export function SignIn({ begin, ended }: { begin: (me: Me) => void; ended: boolean }) {
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [visible, setVisible] = useState(false);
  const { form, errors, problem, busy, submit } = useForm(() => api<Me>('/auth/login', 'POST', { email, password }), begin);
  const check = () =>
    found({
      email: email.trim() ? (/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email.trim()) ? undefined : 'Enter a valid email address.') : 'This is required.',
      password: password ? undefined : 'This is required.',
    });
  return (
    <main className="gate" tabIndex={-1}>
      <form ref={form} className="card narrow" noValidate onSubmit={(e) => void submit(e, check())}>
        <Header title="Sign in to ReleaseGuard" />
        {ended && <p role="status">Your session ended. Sign in again to continue.</p>}
        <Problem problem={problem} errors={errors} shown={['email', 'password']} />
        <Field label="Email" name="email" errors={errors} required>
          {(p) => <input {...p} type="email" autoComplete="username" maxLength={254} value={email} onChange={(e) => setEmail(e.target.value)} />}
        </Field>
        <Field label="Password" name="password" errors={errors} required>
          {(p) => (
            <input {...p} type={visible ? 'text' : 'password'} autoComplete="current-password" maxLength={128} value={password} onChange={(e) => setPassword(e.target.value)} />
          )}
        </Field>
        <label className="tick">
          <input type="checkbox" checked={visible} onChange={(e) => setVisible(e.target.checked)} /> Show password
        </label>
        <button className="primary" aria-disabled={busy || undefined}>
          {busy ? 'Signing in…' : 'Sign in'}
        </button>
        <p className="small">Forgotten your password? Ask a workspace administrator to reset it.</p>
      </form>
    </main>
  );
}

export function PasswordForm({ first, begin, saved }: { first?: boolean; begin: (me: Me) => void; saved?: () => void }) {
  const [currentPassword, setCurrent] = useState('');
  const [newPassword, setNew] = useState('');
  const [repeat, setRepeat] = useState('');
  const { form, errors, problem, busy, submit } = useForm(
    () => api<Me>('/auth/password', 'POST', { currentPassword, newPassword }),
    (me) => {
      begin(me);
      saved?.();
    },
  );
  const check = () =>
    found({
      currentPassword: currentPassword ? undefined : 'This is required.',
      newPassword: length(newPassword, 12, 128),
      repeat: repeat === newPassword ? undefined : 'The two new passwords differ.',
    });
  return (
    <form ref={form} className="card narrow" noValidate onSubmit={(e) => void submit(e, check())}>
      <Header
        title={first ? 'Choose your own password' : 'Change password'}
        lead={first ? 'You signed in with a temporary password. Replace it to continue.' : 'This signs you out everywhere else.'}
      />
      <Problem problem={problem} errors={errors} shown={['currentPassword', 'newPassword', 'repeat']} />
      <Field label={first ? 'Temporary password' : 'Current password'} name="currentPassword" errors={errors} required>
        {(p) => <input {...p} type="password" autoComplete="current-password" maxLength={128} value={currentPassword} onChange={(e) => setCurrent(e.target.value)} />}
      </Field>
      <Field label="New password" name="newPassword" errors={errors} hint="At least 12 characters." required>
        {(p) => <input {...p} type="password" autoComplete="new-password" maxLength={128} value={newPassword} onChange={(e) => setNew(e.target.value)} />}
      </Field>
      <Field label="New password again" name="repeat" errors={errors} required>
        {(p) => <input {...p} type="password" autoComplete="new-password" maxLength={128} value={repeat} onChange={(e) => setRepeat(e.target.value)} />}
      </Field>
      <button className="primary" aria-disabled={busy || undefined}>
        Save password
      </button>
    </form>
  );
}
