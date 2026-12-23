import { useState, type FormEvent } from 'react';
import { Link, useNavigate } from 'react-router';
import { api, ApiError } from '../api.ts';
import { useShop } from '../shop-context.tsx';

const modes = {
  login: { title: 'Sign in', path: '/api/session', testId: 'login-submit', autoComplete: 'current-password' },
  register: { title: 'Create account', path: '/api/accounts', testId: 'register-submit', autoComplete: 'new-password' },
} as const;

export function AccountPage({ mode }: { mode: keyof typeof modes }) {
  const { title, path, testId, autoComplete } = modes[mode];
  const { setEmail } = useShop();
  const navigate = useNavigate();
  const [error, setError] = useState<ApiError | null>(null);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    setError(null);
    try {
      const account = await api<{ email: string }>('POST', path, {
        email: form.get('email'),
        password: form.get('password'),
      });
      setEmail(account.email);
      navigate('/products');
    } catch (problem) {
      setError(problem as ApiError);
    }
  }

  return (
    <div className="narrow">
      <h1>{title}</h1>
      {/* Shreshth :: noValidate: the shop's own checks must run, not the browser's. */}
      <form onSubmit={submit} noValidate>
        <label htmlFor="email">Email</label>
        <input id="email" name="email" type="email" autoComplete="email" aria-invalid={error?.field === 'email'} />
        <label htmlFor="password">Password</label>
        <input id="password" name="password" type="password" autoComplete={autoComplete} aria-invalid={error?.field === 'password'} />
        {error?.message && <p role="alert">{error.message}</p>}
        <button type="submit" data-testid={testId}>
          {title}
        </button>
      </form>
      {mode === 'login' ? (
        <p>
          New here? <Link to="/register">Register for an account</Link>
        </p>
      ) : (
        <p>
          Already registered? <Link to="/login">Go to sign in</Link>
        </p>
      )}
    </div>
  );
}
