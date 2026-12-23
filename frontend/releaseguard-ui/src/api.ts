export type Role = 'ADMIN' | 'QA_LEAD' | 'QA_ENGINEER' | 'DEVELOPER' | 'VIEWER';
export type Priority = 'CRITICAL' | 'HIGH' | 'MEDIUM' | 'LOW';
export type RequirementStatus = 'DRAFT' | 'READY_FOR_GENERATION' | 'TESTS_GENERATED' | 'IN_REVIEW' | 'ACCEPTED';

export interface Workspace {
  id: string;
  name: string;
  timezone: string;
  runTimeoutMinutes: number;
  stepTimeoutSeconds: number;
  version: number;
}
export interface Me {
  user: { id: string; email: string; displayName: string };
  role: Role;
  mustChangePassword: boolean;
  workspace: Workspace | null;
  workspaces: { id: string; name: string; role: Role }[];
}
export interface Member {
  id: string;
  userId: string;
  displayName: string;
  email: string;
  role: Role;
  status: 'ACTIVE' | 'REVOKED';
  passwordPending: boolean;
  lastLoginAt: string | null;
  temporaryPassword: string | null;
}
export interface Environment {
  id: string;
  projectId: string;
  name: 'DEVELOPMENT' | 'QA' | 'STAGING';
  baseUrl: string | null;
  allowedRoutePrefixes: string[];
  healthCheckPath: string | null;
  browser: 'CHROMIUM';
  status: 'ACTIVE' | 'DISABLED' | 'CONNECTION_ERROR';
  credentialRefs: Record<string, string> | null;
  configurationVersion: number;
  lastCheck: WorkerTask | null;
  updatedAt: string;
  version: number;
}
export interface WorkerTask {
  id: string;
  status: 'PENDING' | 'SUCCEEDED' | 'FAILED';
  diagnosticCode: string | null;
  buildLabel: string | null;
  environmentVersion: number;
  createdAt: string;
  completedAt: string | null;
}
export interface DiscoveryPage {
  part: number;
  route: string;
  stateKey: string;
  status: 'SUCCEEDED' | 'FAILED';
  errorCode: string | null;
  elementCount: number;
}
export interface Discovery {
  summary: {
    id: string;
    status: 'PENDING' | 'SUCCEEDED' | 'PARTIAL' | 'FAILED';
    diagnosticCode: string | null;
    buildLabel: string | null;
    requestedBy: string;
    createdAt: string;
    completedAt: string | null;
    pageCount: number;
    finishedPages: number;
    elementCount: number;
  };
  outdated: boolean;
  pages: DiscoveryPage[];
}
export interface Locator {
  strategy: 'ROLE' | 'LABEL' | 'PLACEHOLDER' | 'TEXT' | 'TEST_ID';
  role?: string;
  value: string;
}
export interface DiscoveredElement {
  id: string;
  elementKey: string;
  route: string;
  stateKey: string;
  role: string | null;
  accessibleName: string | null;
  testId: string | null;
  text: string | null;
  locator: Locator | null;
  matchCount: number;
  verification: 'VERIFIED' | 'AMBIGUOUS' | 'UNVERIFIED';
}
export type JourneyAction = 'NAVIGATE' | 'CLICK' | 'FILL' | 'SELECT_OPTION' | 'CHECK' | 'UNCHECK' | 'WAIT_FOR_VISIBLE';
export interface JourneyStep {
  stepKey: string;
  action: JourneyAction;
  relativePath?: string;
  locator?: Locator;
  source?: { snapshotId: string; elementKey: string };
  valueRef?: string;
  literal?: string;
  option?: { value: string };
}
export interface Journey {
  id: string;
  stateKey: string;
  steps: JourneyStep[];
  status: 'DRAFT' | 'APPROVED';
  approvedBy: string | null;
  approvedAt: string | null;
  version: number;
}
export interface Project {
  id: string;
  projectKey: string;
  name: string;
  description: string;
  status: 'ACTIVE' | 'ARCHIVED' | 'CONNECTION_ERROR';
  owner: { id: string; displayName: string };
  environments: Environment[];
  requirementCount: number;
  testCaseCount: number;
  latestRun: { id: string; displayKey: string; status: RunStatus; queuedAt: string } | null;
  createdAt: string;
  updatedAt: string;
  version: number;
}
export interface ProjectRef {
  id: string;
  projectKey: string;
  name: string;
  status: Project['status'];
}
export interface RequirementRow {
  id: string;
  displayKey: string;
  title: string;
  project: ProjectRef;
  status: RequirementStatus;
  priority: Priority;
  revision: number;
  criteriaCount: number;
  updatedAt: string;
}
export interface Revision {
  revision: number;
  title: string;
  description: string;
  priority: Priority;
  tags: string[];
  sourceReference: string | null;
  acceptanceCriteria: { key: string; description: string }[];
  author: string;
  createdAt: string;
}
export interface Requirement extends Revision {
  id: string;
  displayKey: string;
  project: ProjectRef;
  status: RequirementStatus;
  updatedAt: string;
  version: number;
}
export type TestStatus = 'DRAFT' | 'NEEDS_REVIEW' | 'NEEDS_INPUT' | 'APPROVED' | 'REJECTED' | 'ARCHIVED';
export type TestType = 'FUNCTIONAL' | 'NEGATIVE' | 'EDGE' | 'VALIDATION' | 'REGRESSION' | 'EXPLORATORY';
export type TestAction = JourneyAction | 'ASSERT_VISIBLE' | 'ASSERT_TEXT' | 'ASSERT_URL_PATH' | 'ASSERT_VALUE' | 'ASSERT_COUNT' | 'SCREENSHOT';
export interface TestStep {
  stepKey: string;
  action: TestAction;
  timeoutSeconds: number;
  criterionId?: string;
  locator?: Locator;
  source?: { snapshotId: string; elementKey: string };
  unresolved?: string;
  relativePath?: string;
  valueRef?: string;
  literal?: string;
  option?: { value: string };
  expectedText?: string;
  matchMode?: 'EXACT' | 'CONTAINS';
  expectedPath?: string;
  expectedValue?: string;
  expectedValueRef?: string;
  expectedCount?: number;
  label?: string;
}
export interface TestPlan {
  title: string;
  objective: string;
  testType: TestType;
  priority: Priority;
  criterionIds: string[];
  preconditions: string[];
  steps: TestStep[];
  expectedAssertions: TestStep[];
}
export interface TestCaseRow {
  id: string;
  displayKey: string;
  title: string;
  project: ProjectRef;
  requirement: { id: string; displayKey: string; title: string; revision: number | null; currentRevision: number } | null;
  testType: TestType;
  priority: Priority;
  status: TestStatus;
  versionNumber: number;
  versionId: string;
  source: 'AI' | 'MANUAL';
  simulated: boolean;
  updatedAt: string;
  version: number;
}
export interface TestCaseVersion {
  id: string;
  versionNumber: number;
  requirementRevision: number | null;
  environmentId: string;
  status: TestStatus;
  plan: TestPlan;
  questions: string[];
  contentHash: string;
  createdBy: string;
  createdAt: string;
  reviewedBy: string | null;
  reviewedAt: string | null;
  reason: string | null;
}
export interface TestCase {
  summary: TestCaseRow;
  current: TestCaseVersion;
  problems: { at: string; code: string; message: string }[];
  criteria: { key: string; description: string }[];
}
export interface GenerationJob {
  id: string;
  requirementId: string;
  requirementKey: string;
  requirementRevision: number;
  snapshotId: string;
  status: 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED';
  provider: string;
  model: string;
  simulated: boolean;
  focus: string[];
  scenarioCount: string;
  requestedBy: string;
  errorCode: string | null;
  testCases: { id: string; displayKey: string; title: string; status: TestStatus }[];
  refused: { title: string; reason: string }[];
  calls: number;
  inputTokens: number | null;
  outputTokens: number | null;
  estimatedCostUsd: number | null;
  createdAt: string;
  completedAt: string | null;
}
export interface Coverage {
  requirementId: string;
  revision: number;
  criteria: { key: string; description: string; tests: number; approved: number }[];
  tests: TestCaseRow[];
  generations: GenerationJob[];
  generator: { provider: string; model: string; simulated: boolean };
  hints: { at: string; code: string; message: string; blocking: boolean }[];
}
export type RunStatus = 'QUEUED' | 'RUNNING' | 'PASSED' | 'FAILED' | 'ERROR' | 'TIMED_OUT' | 'CANCELLED';
export type CaseStatus = RunStatus | 'SKIPPED';
export type SourceType = 'BUG' | 'REQUIREMENT' | 'TEST_CASE';
export interface TestRun {
  id: string;
  displayKey: string;
  project: { id: string; projectKey: string; name: string };
  environment: { id: string; name: string };
  status: RunStatus;
  errorCode: string | null;
  cancelRequested: boolean;
  counts: Record<'total' | 'queued' | 'running' | 'passed' | 'failed' | 'error' | 'timedOut' | 'skipped' | 'cancelled', number>;
  trigger: 'MANUAL' | 'RERUN' | 'REGRESSION';
  regressionFor: { type: SourceType; id: string; displayKey: string } | null;
  rerunOf: { id: string; displayKey: string } | null;
  startedBy: { id: string; displayName: string };
  queuedAt: string;
  startedAt: string | null;
  completedAt: string | null;
  durationMs: number | null;
}
export interface TestRunPage extends Paged<TestRun> {
  counts: Partial<Record<RunStatus, number>>;
  people: { id: string; displayName: string }[];
}
export interface TestRunCase {
  resultId: string;
  testCaseId: string;
  testCaseVersionId: string;
  displayKey: string;
  title: string;
  versionNumber: number;
  sequence: number;
  status: CaseStatus;
  attempts: number;
  passedOnRetry: boolean;
  failureSummary: string | null;
  startedAt: string | null;
  completedAt: string | null;
  durationMs: number | null;
}
export interface TestRunDetail {
  summary: TestRun;
  settings: {
    browser: string;
    executionMode: string;
    retryCount: number;
    stepTimeoutSeconds: number;
    overallTimeoutSeconds: number;
    captureScreenshots: boolean;
    captureTrace: boolean;
    captureConsoleNetworkSummary: boolean;
  };
  runNote: string;
  buildLabel: string | null;
  environmentVersion: number;
  workerVersion: string | null;
  notice: 'MESSAGING_UNAVAILABLE' | 'WAITING_FOR_WORKER' | null;
  cases: TestRunCase[];
  reasons: Record<string, Reason[]>;
}
export interface Artifact {
  id: string;
  resultId: string;
  runId: string;
  attempt: number;
  type: 'SCREENSHOT' | 'TRACE_ZIP' | 'CONSOLE_LOG' | 'NETWORK_SUMMARY';
  state: 'STORED' | 'DISCARDED' | 'UPLOAD_FAILED' | 'NOT_CAPTURED';
  scanStatus: string;
  reasonCode: string | null;
  stepKey: string | null;
  fileName: string;
  contentType: string | null;
  sizeBytes: number | null;
  sha256: string | null;
  createdAt: string;
}
export interface TestAttempt {
  attempt: number;
  status: CaseStatus;
  startedAt: string;
  completedAt: string | null;
  durationMs: number | null;
  errorType: string | null;
  errorMessage: string | null;
  signals: Record<string, unknown> | null;
  artifacts: Artifact[];
}
export interface Classification {
  attempt: number;
  status: 'PENDING' | 'COMPLETED' | 'FAILED';
  category: 'APPLICATION_BUG' | 'TEST_SCRIPT_ERROR' | 'ENVIRONMENT_FAILURE' | 'NETWORK_FAILURE' | 'UNKNOWN' | null;
  score: number | null;
  reason: string | null;
  modelVersion: string | null;
  signals: string[];
  flakiness: { status: 'INSUFFICIENT_HISTORY' | 'CALCULATED'; comparableRuns: number; passes: number | null; failures: number | null; riskScore: number | null; flaky: boolean } | null;
  requestedAt: string;
  completedAt: string | null;
}
export interface Follow {
  id: string;
  displayKey: string;
  status: string;
}
export interface TestResult {
  classification: Classification | null;
  investigations: Follow[];
  bugs: Follow[];
  result: TestRunCase;
  run: { id: string; displayKey: string; status: RunStatus };
  attempts: TestAttempt[];
}
export interface StepResult {
  attempt: number;
  stepKey: string;
  sequence: number;
  action: TestAction;
  locator: string | null;
  status: CaseStatus;
  startedAt: string;
  durationMs: number;
  expected: string | null;
  actual: string | null;
  errorType: string | null;
  errorMessage: string | null;
  locatorMatchCount: number | null;
}
export type FailureCategory = NonNullable<Classification['category']>;
export type InvestigationStatus = 'PENDING_CLASSIFICATION' | 'CLASSIFIED' | 'ANALYSIS_PENDING' | 'READY_FOR_REVIEW' | 'REVIEWED' | 'DISMISSED' | 'FAILED';
export interface Investigation {
  id: string;
  displayKey: string;
  project: { id: string; projectKey: string; name: string };
  run: { id: string; displayKey: string };
  resultId: string;
  attempt: number;
  test: { id: string; displayKey: string; title: string; versionNumber: number };
  status: InvestigationStatus;
  errorCode: string | null;
  modelCategory: FailureCategory | null;
  modelScore: number | null;
  outcome: 'HYPOTHESES' | 'INSUFFICIENT_EVIDENCE' | null;
  probableCategory: FailureCategory | null;
  simulated: boolean;
  requestedBy: string;
  createdAt: string;
  completedAt: string | null;
  decision: { by: string; at: string; dismissReason: string | null; causeConfirmed: boolean; category: string | null; conclusion: string | null } | null;
  version: number;
}
export interface InvestigationPage extends Paged<Investigation> {
  counts: Record<'awaitingReview' | 'applicationBug' | 'testScriptError' | 'environmentOrNetwork' | 'unknown', number>;
}
export interface EvidenceItem {
  id: string;
  kind: string;
  source: 'PERSON' | 'BROWSER' | 'RELEASEGUARD' | 'MODEL';
  text: string;
  artifactId: string | null;
}
export interface Analysis {
  outcome: 'HYPOTHESES' | 'INSUFFICIENT_EVIDENCE';
  summary: string;
  summaryEvidenceIds: string[];
  observedFacts: { text: string; evidenceIds: string[] }[];
  probableCategory: FailureCategory;
  hypotheses: { text: string; confidenceLabel: 'LOW' | 'MEDIUM' | 'HIGH'; supportingEvidenceIds: string[]; contradictingEvidenceIds: string[]; unknowns: string[] }[];
  recommendedChecks: string[];
  limitations: string[];
  draftBug: { title: string; observedBehaviour: string; expectedBehaviour: string; evidenceIds: string[] } | null;
}
export interface InvestigationDetail {
  summary: Investigation;
  recorded: { resultStatus: CaseStatus; attempts: number; failureSummary: string | null; environment: string; browser: string };
  use: { provider: string; model: string; promptVersion: string; calls: number; inputTokens: number | null; outputTokens: number | null; estimatedCostUsd: number | null };
  evidence: EvidenceItem[];
  analysis: Analysis | null;
  bug: { id: string; displayKey: string } | null;
}
export type BugStatus = 'OPEN' | 'IN_PROGRESS' | 'RESOLVED' | 'CLOSED';
export interface Bug {
  id: string;
  displayKey: string;
  title: string;
  project: { id: string; projectKey: string; name: string };
  severity: Priority;
  priority: Priority;
  status: BugStatus;
  fixDecision: 'VERIFIED' | 'UNRESOLVED' | null;
  assignee: { id: string; displayName: string } | null;
  test: { id: string; displayKey: string; title: string; versionNumber: number | null } | null;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
  version: number;
}
export interface BugPage extends Paged<Bug> {
  counts: Record<'open' | 'inProgress' | 'resolved' | 'highOrCritical', number>;
  people: { id: string; displayName: string }[];
}
export interface BugFile {
  id: string;
  type: string;
  fileName: string;
  stepKey: string | null;
}
export interface BugPlace {
  environment: string;
  browser: string;
  buildLabel: string | null;
  configurationVersion: number | null;
}
export interface BugDraft {
  resultId: string;
  project: Bug['project'];
  run: { id: string; displayKey: string };
  test: Bug['test'];
  title: string;
  observedBehaviour: string;
  expectedBehaviour: string;
  reproductionSteps: string[];
  place: BugPlace;
  evidence: BugFile[];
}
export interface BugDetail {
  summary: Bug;
  observedBehaviour: string;
  expectedBehaviour: string | null;
  reproductionSteps: string[];
  requirement: { id: string; displayKey: string; title: string } | null;
  run: { id: string; displayKey: string } | null;
  resultId: string | null;
  place: BugPlace | null;
  investigation: { id: string; displayKey: string; causeConfirmed: boolean; simulated: boolean } | null;
  evidence: BugFile[];
  history: { from: BugStatus | null; to: BugStatus; by: string; at: string; note: string | null }[];
  notes: { id: string; by: string; at: string; text: string }[];
  fix: BugFix;
}
export type FixOutcome = 'VERIFIED' | 'FAILED' | 'UNRESOLVED';
export interface FixCheck {
  run: { id: string; displayKey: string; status: RunStatus };
  environment: string;
  startedBy: string;
  startedAt: string;
  current: boolean;
  passed: number;
  total: number;
  evidence: 'PASSED' | 'FAILED' | 'INCONCLUSIVE' | null;
  findings: ('TESTS_FAILED' | 'NOT_COMPLETE' | 'PASSED_ON_RETRY' | 'LINKED_TEST_MISSING' | 'SAME_BUILD')[];
  decision: { outcome: FixOutcome; note: string | null; by: string; at: string } | null;
}
export interface BugFix {
  state: 'NOT_RESOLVED' | 'NOT_CHECKED' | 'CHECKING' | 'DECISION_NEEDED' | FixOutcome;
  checks: FixCheck[];
}
export interface Reason {
  code: string;
  text: string;
}
export interface Recommendation {
  testCaseId: string;
  versionId: string;
  displayKey: string;
  title: string;
  versionNumber: number;
  priority: Priority;
  testType: string;
  requirement: { id: string; displayKey: string } | null;
  reasons: Reason[];
  suggested: boolean;
  blocked: { code: string; message: string } | null;
  warnings: { code: string; message: string }[];
  lastResult: { resultId: string; runId: string; runKey: string; status: CaseStatus; buildLabel: string | null; at: string } | null;
  stability: { passed: number; failed: number; other: number };
}
export interface Recommendations {
  source: { type: SourceType; id: string; displayKey: string; title: string; status: string };
  project: { id: string; projectKey: string; name: string };
  environment: { id: string; name: string; status: string };
  environments: { id: string; name: string; status: string }[];
  items: Recommendation[];
  unrelatedApproved: number;
}
type Counts<K extends string> = Record<'total' | K, number>;
export interface CategoryCount {
  category: FailureCategory;
  count: number;
}
export interface Dashboard {
  filter: { projectId: string | null; environment: string | null; from: string | null; to: string | null; timezone: string };
  generatedAt: string;
  projects: Counts<'active' | 'connectionError' | 'archived'>;
  environments: Counts<'active' | 'connectionError' | 'disabled'>;
  requirements: Counts<'withApprovedTest'>;
  testCases: Counts<'approved' | 'toReview' | 'draft' | 'rejected'>;
  runs: { counts: Counts<'queued' | 'running' | 'passed' | 'failed' | 'error' | 'timedOut' | 'cancelled' | 'regression'>; passRate: number | null };
  results: { counts: Counts<'waiting' | 'passed' | 'failed' | 'timedOut' | 'error' | 'skipped' | 'cancelled' | 'passedOnRetry'>; passRate: number | null };
  failures: { total: number; categories: CategoryCount[]; notClassified: number };
  confirmedCauses: CategoryCount[];
  flaky: { total: number; tests: { testCaseId: string; displayKey: string; title: string; resultId: string; passes: number; failures: number; comparableRuns: number; riskScore: number }[] };
  investigationsToReview: number;
  bugs: Counts<'open' | 'inProgress' | 'resolved' | 'closed' | 'fixNotVerified'>;
  trend: { day: string; passed: number; failed: number; error: number }[];
  recentRuns: TestRun[];
  health: {
    project: { id: string; projectKey: string; name: string };
    environment: { id: string; name: string; status: string };
    approvedTests: number;
    runs: number;
    passed: number;
    failed: number;
    passRate: number | null;
    lastRun: { id: string; displayKey: string; status: RunStatus } | null;
  }[];
}
export interface AuditEvent {
  id: string;
  entityType: string;
  action: string;
  actor: string;
  before: Record<string, unknown> | null;
  after: Record<string, unknown> | null;
  createdAt: string;
}
export interface Paged<T> {
  items: T[];
  page: number;
  size: number;
  totalItems: number;
  totalPages: number;
}

export type Errors = Record<string, string>;

export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
    readonly fields: Errors = {},
    readonly correlationId?: string,
  ) {
    super(message);
  }
}

export const SESSION_CHANGED = 'releaseguard:session-changed';

const csrfToken = () => /(?:^|; )XSRF-TOKEN=([^;]*)/.exec(document.cookie)?.[1];

export async function api<T>(path: string, method = 'GET', body?: object, once?: string, retried = false): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' };
  if (body) headers['Content-Type'] = 'application/json';
  if (once) headers['Idempotency-Key'] = once;
  const token = csrfToken();
  if (method !== 'GET' && token) headers['X-XSRF-TOKEN'] = decodeURIComponent(token);
  let response: Response;
  try {
    response = await fetch(`/api/v1${path}`, {
      method,
      headers,
      ...(body && { body: JSON.stringify(body) }),
      signal: AbortSignal.timeout(20_000),
    });
  } catch {
    throw new ApiError(0, 'UNREACHABLE', 'The server did not answer. Check that it is running, then try again.');
  }
  if (response.status === 204) return undefined as T;
  const data = await response.json().catch(() => null);
  if (response.ok && data !== null) return data as T;
  const code: string = data?.code ?? 'UNKNOWN';
  if (code === 'CSRF_TOKEN_INVALID' && !retried) {
    await fetch('/api/v1/auth/me');
    return api(path, method, body, once, true);
  }
  if ((response.status === 401 && path !== '/auth/login' && path !== '/auth/me') || code === 'PASSWORD_CHANGE_REQUIRED') {
    window.dispatchEvent(new Event(SESSION_CHANGED));
  }
  const fields: Errors = {};
  for (const error of data?.fieldErrors ?? []) {
    fields[error.field] ??= error.message;
    fields[error.field.replace(/\[\d+\]$/, '')] ??= error.message;
  }
  throw new ApiError(
    response.status,
    code,
    data?.message ?? 'The server sent an answer this page could not read. Try again.',
    fields,
    data?.correlationId,
  );
}
