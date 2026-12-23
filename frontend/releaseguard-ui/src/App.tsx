import { useEffect, useRef, useState } from 'react';
import { Link, NavLink, Route, Routes, useLocation } from 'react-router';
import { api, type Me } from './api';
import { CoreStatus } from './CoreStatus';
import { ApplicationMap } from './pages/ApplicationMap';
import { BugDetail, Bugs, EditBug, NewBug } from './pages/Bugs';
import { InvestigationDetail, Investigations } from './pages/Investigations';
import { JourneyForm } from './pages/Journey';
import { EnvironmentForm } from './pages/Environment';
import { Overview } from './pages/Overview';
import { Regression } from './pages/Regression';
import { EditProject, NewProject, ProjectDetail, Projects } from './pages/Projects';
import { EditRequirement, NewRequirement, RequirementDetail, Requirements } from './pages/Requirements';
import { GenerateTests } from './pages/Generation';
import { NewRun, RunDetail, Runs } from './pages/Runs';
import { TestCaseDetail, TestCases } from './pages/TestCases';
import { EditTestCase, NewTestCase } from './pages/TestCaseForm';
import { AuditSettings, ChangePassword, GeneralSettings, MemberSettings } from './pages/Settings';
import { SessionGate, useSession } from './session';
import { Header, label } from './ui';
import { navigation, pages } from './navigation';

function NotFound() {
  return (
    <>
      <Header title="Page not found" lead="Check the address, or choose a page from the navigation." />
    </>
  );
}

function Account() {
  const { me, workspace, begin } = useSession();
  const [problem, setProblem] = useState('');
  const run = (action: () => Promise<Me | null>) => {
    setProblem('');
    action().then(begin, (e: Error) => setProblem(e.message));
  };
  return (
    <div className="account">
      {problem && <span role="alert">{problem}</span>}
      {me.workspaces.length > 1 && (
        <select
          aria-label="Workspace"
          value={workspace.id}
          onChange={(e) => {
            const workspaceId = e.target.value;
            run(() => api<Me>('/auth/workspace', 'POST', { workspaceId }));
          }}
        >
          {me.workspaces.map((w) => (
            <option key={w.id} value={w.id}>
              {w.name}
            </option>
          ))}
        </select>
      )}
      <span>
        {me.user.displayName} <span className="small">{label(me.role)}</span>
      </span>
      <Link to="/account/password">Change password</Link>
      <button type="button" onClick={() => run(() => api('/auth/logout', 'POST').then(() => null))}>
        Sign out
      </button>
    </div>
  );
}

export const App = () => (
  <SessionGate>
    <Shell />
  </SessionGate>
);

function Shell() {
  const { workspace } = useSession();
  const [menuOpen, setMenuOpen] = useState(false);
  const { pathname } = useLocation();
  const main = useRef<HTMLElement>(null);
  const menuButton = useRef<HTMLButtonElement>(null);
  const firstRender = useRef(true);
  const current = pages.find((page) => page.path === pathname) ?? pages.find((page) => page.path !== '/' && pathname.startsWith(`${page.path}/`));
  const title = current?.title ?? (pathname.startsWith('/account/') ? 'Account' : 'Page not found');

  useEffect(() => {
    setMenuOpen(false);
    if (firstRender.current) {
      firstRender.current = false;
    } else {
      main.current?.focus({ preventScroll: true });
    }
  }, [pathname]);

  useEffect(() => {
    if (!menuOpen) return;
    const close = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        setMenuOpen(false);
        menuButton.current?.focus();
      }
    };
    document.addEventListener('keydown', close);
    return () => document.removeEventListener('keydown', close);
  }, [menuOpen]);

  return (
    <div className="shell">
      <a className="skip" href="#main">
        Skip to content
      </a>
      <aside id="sidebar" className={menuOpen ? 'sidebar open' : 'sidebar'}>
        <div className="brand">
          <span className="mark" aria-hidden="true">
            R
          </span>
          <div>
            <strong>releaseguard</strong>
            <span>Quality engineering</span>
          </div>
        </div>
        <nav aria-label="Main navigation">
          {navigation.map((group) => (
            <div key={group.label} role="group" aria-label={group.label}>
              <div className="nav-label" aria-hidden="true">
                {group.label}
              </div>
              {group.pages.map((page) => (
                <NavLink key={page.path} to={page.path} end={page.path === '/'} className="nav-item">
                  <span aria-hidden="true" className="nav-icon">
                    {page.icon}
                  </span>
                  {page.title}
                </NavLink>
              ))}
            </div>
          ))}
        </nav>
      </aside>
      <div className="main-area">
        <header className="topbar">
          <button
            ref={menuButton}
            type="button"
            className="menu"
            aria-expanded={menuOpen}
            aria-controls="sidebar"
            onClick={() => setMenuOpen((open) => !open)}
          >
            <span aria-hidden="true">☰</span> Menu
          </button>
          <span className="crumb">
            {workspace.name} <span aria-hidden="true">/</span> <strong>{title}</strong>
          </span>
          <Account />
        </header>
        <main id="main" ref={main} tabIndex={-1}>
          <Routes>
            <Route path="/" element={<Overview />} />
            <Route path="/regression" element={<Regression />} />
            <Route path="/projects" element={<Projects />} />
            <Route path="/projects/new" element={<NewProject />} />
            <Route path="/projects/:id" element={<ProjectDetail />} />
            <Route path="/projects/:id/edit" element={<EditProject />} />
            <Route path="/projects/:id/environments/new" element={<EnvironmentForm />} />
            <Route path="/projects/:id/environments/:environmentId" element={<EnvironmentForm />} />
            <Route path="/projects/:id/environments/:environmentId/map" element={<ApplicationMap />} />
            <Route path="/projects/:id/environments/:environmentId/journeys/new" element={<JourneyForm />} />
            <Route path="/projects/:id/environments/:environmentId/journeys/:journeyId" element={<JourneyForm />} />
            <Route path="/requirements" element={<Requirements />} />
            <Route path="/requirements/new" element={<NewRequirement />} />
            <Route path="/requirements/:id" element={<RequirementDetail />} />
            <Route path="/requirements/:id/edit" element={<EditRequirement />} />
            <Route path="/requirements/:id/generate" element={<GenerateTests />} />
            <Route path="/test-cases" element={<TestCases />} />
            <Route path="/test-cases/new" element={<NewTestCase />} />
            <Route path="/test-cases/:id" element={<TestCaseDetail />} />
            <Route path="/test-cases/:id/edit" element={<EditTestCase />} />
            <Route path="/executions" element={<Runs />} />
            <Route path="/executions/new" element={<NewRun />} />
            <Route path="/executions/:id" element={<RunDetail />} />
            <Route path="/investigations" element={<Investigations />} />
            <Route path="/investigations/:id" element={<InvestigationDetail />} />
            <Route path="/bugs" element={<Bugs />} />
            <Route path="/bugs/new" element={<NewBug />} />
            <Route path="/bugs/:id" element={<BugDetail />} />
            <Route path="/bugs/:id/edit" element={<EditBug />} />
            <Route path="/settings" element={<GeneralSettings />} />
            <Route path="/settings/members" element={<MemberSettings />} />
            <Route path="/settings/audit" element={<AuditSettings />} />
            <Route path="/account/password" element={<ChangePassword />} />
            <Route path="*" element={<NotFound />} />
          </Routes>
        </main>
        <footer>
          <span>ReleaseGuard 1.0.0 · Local development</span>
          <CoreStatus />
        </footer>
      </div>
    </div>
  );
}
