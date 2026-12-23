import { useQuery, useQueryClient } from '@tanstack/react-query';
import { createContext, useContext, useEffect, useState, type ReactNode } from 'react';
import { api, ApiError, SESSION_CHANGED, type Me, type Role, type Workspace } from './api';
import { PasswordForm, SignIn } from './pages/SignIn';
import { Failure, Loading, useKeepFocus } from './ui';

export interface Session {
  me: Me;
  workspace: Workspace;
  begin: (me: Me | null) => void;
}
const Context = createContext<Session | null>(null);

export function useSession(): Session {
  const session = useContext(Context);
  if (!session) throw new Error('No session');
  return session;
}

export const canManage = (role: Role) => role === 'ADMIN' || role === 'QA_LEAD';
export const canWrite = (role: Role) => role !== 'VIEWER';

export const canTest = (role: Role) => canManage(role) || role === 'QA_ENGINEER';

export function useTime() {
  const { workspace } = useSession();
  return (iso: string) =>
    new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short', timeZone: workspace.timezone }).format(
      new Date(iso),
    );
}

export function SessionGate({ children }: { children: ReactNode }) {
  const client = useQueryClient();
  const [ended, setEnded] = useState(false);
  useKeepFocus();
  const { data, error, refetch } = useQuery({
    queryKey: ['me'],
    queryFn: () =>
      api<Me>('/auth/me').catch((e: unknown) => {
        if (e instanceof ApiError && e.status === 401) return null;
        throw e;
      }),
    staleTime: Infinity,
  });

  useEffect(() => {
    const check = () => {
      setEnded(true);
      void client.invalidateQueries({ queryKey: ['me'] });
    };
    window.addEventListener(SESSION_CHANGED, check);
    return () => window.removeEventListener(SESSION_CHANGED, check);
  }, [client]);

  const begin = (me: Me | null) => {
    setEnded(false);
    client.removeQueries({ predicate: (query) => query.queryKey[0] !== 'me' && query.queryKey[0] !== 'core-readiness' });
    client.setQueryData(['me'], me);
  };

  if (data === undefined) {
    return <main className="gate" tabIndex={-1}>{error ? <Failure error={error} retry={() => void refetch()} /> : <Loading />}</main>;
  }
  if (data === null) return <SignIn begin={begin} ended={ended} />;
  if (data.mustChangePassword || !data.workspace) {
    return (
      <main className="gate" tabIndex={-1}>
        <PasswordForm first begin={begin} />
      </main>
    );
  }
  return (
    <Context.Provider value={{ me: data, workspace: data.workspace, begin }} key={data.workspace.id + data.user.id}>
      {children}
    </Context.Provider>
  );
}
