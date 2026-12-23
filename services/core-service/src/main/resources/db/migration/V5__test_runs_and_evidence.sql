-- M6: test runs, their results and evidence.

ALTER TABLE projects ADD COLUMN last_run_number INTEGER NOT NULL DEFAULT 0;

CREATE TABLE test_runs (
    id                      UUID PRIMARY KEY,
    display_key             VARCHAR(32)  NOT NULL,
    workspace_id            UUID         NOT NULL REFERENCES workspaces,
    project_id              UUID         NOT NULL REFERENCES projects,
    environment_id          UUID         NOT NULL REFERENCES environments,
    -- What the Worker was told. Later changes to the environment do not touch it.
    environment_snapshot    JSONB        NOT NULL,
    execution_id            UUID         NOT NULL UNIQUE,
    status                  VARCHAR(20)  NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'PASSED', 'FAILED', 'ERROR', 'TIMED_OUT', 'CANCELLED')),
    error_code              VARCHAR(80),
    browser                 VARCHAR(20)  NOT NULL CHECK (browser = 'CHROMIUM'),
    execution_mode          VARCHAR(20)  NOT NULL CHECK (execution_mode = 'SEQUENTIAL'),
    retry_count             INTEGER      NOT NULL CHECK (retry_count BETWEEN 0 AND 2),
    step_timeout_seconds    INTEGER      NOT NULL CHECK (step_timeout_seconds BETWEEN 1 AND 60),
    overall_timeout_seconds INTEGER      NOT NULL CHECK (overall_timeout_seconds BETWEEN 60 AND 1800),
    capture_screenshots     BOOLEAN      NOT NULL,
    capture_trace           BOOLEAN      NOT NULL,
    capture_summary         BOOLEAN      NOT NULL,
    run_note                VARCHAR(500) NOT NULL DEFAULT '',
    trigger_type            VARCHAR(20)  NOT NULL CHECK (trigger_type IN ('MANUAL', 'RERUN')),
    rerun_of                UUID         REFERENCES test_runs,
    requested_by            UUID         NOT NULL REFERENCES users,
    idempotency_key         VARCHAR(128) NOT NULL,
    request_hash            VARCHAR(128) NOT NULL,
    correlation_id          UUID         NOT NULL,
    -- The one Worker whose results count.
    worker_id               VARCHAR(80),
    worker_version          VARCHAR(64),
    target_build_label      VARCHAR(120),
    -- Renewed by heartbeats. A run without a living Worker ends as ERROR.
    lease_expires_at        TIMESTAMPTZ,
    -- The Worker's last word, kept until every result it announced has arrived.
    completion              JSONB,
    cancel_requested_at     TIMESTAMPTZ,
    cancel_requested_by     UUID         REFERENCES users,
    queued_at               TIMESTAMPTZ  NOT NULL DEFAULT now(),
    started_at              TIMESTAMPTZ,
    completed_at            TIMESTAMPTZ,
    duration_ms             BIGINT,
    CONSTRAINT uq_run_key UNIQUE (workspace_id, display_key),
    CONSTRAINT uq_run_request UNIQUE (workspace_id, requested_by, idempotency_key),
    CONSTRAINT run_completed_when_final CHECK ((status IN ('QUEUED', 'RUNNING')) = (completed_at IS NULL)),
    CONSTRAINT rerun_names_its_run CHECK ((trigger_type = 'RERUN') = (rerun_of IS NOT NULL))
);
CREATE INDEX idx_run_list ON test_runs (workspace_id, queued_at DESC);
CREATE INDEX idx_run_project ON test_runs (project_id, status);
CREATE INDEX idx_run_open ON test_runs (status, lease_expires_at) WHERE status IN ('QUEUED', 'RUNNING');

CREATE TABLE test_run_cases (
    id                   UUID PRIMARY KEY,
    test_run_id          UUID        NOT NULL REFERENCES test_runs,
    test_case_id         UUID        NOT NULL REFERENCES test_cases,
    test_case_version_id UUID        NOT NULL REFERENCES test_case_versions,
    sequence_no          INTEGER     NOT NULL,
    status               VARCHAR(20) NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'PASSED', 'FAILED', 'ERROR', 'SKIPPED', 'TIMED_OUT', 'CANCELLED')),
    attempt_count        INTEGER     NOT NULL DEFAULT 0,
    passed_on_retry      BOOLEAN     NOT NULL DEFAULT false,
    failure_summary      TEXT,
    started_at           TIMESTAMPTZ,
    completed_at         TIMESTAMPTZ,
    duration_ms          BIGINT,
    CONSTRAINT uq_run_case UNIQUE (test_run_id, test_case_version_id),
    CONSTRAINT retry_means_passed CHECK (NOT passed_on_retry OR (status = 'PASSED' AND attempt_count > 1))
);
CREATE INDEX idx_run_case_status ON test_run_cases (test_run_id, status);
CREATE INDEX idx_run_case_test ON test_run_cases (test_case_id);

-- Every try is kept, so a pass after a retry never hides the first failure.
CREATE TABLE test_case_attempts (
    id                     UUID PRIMARY KEY,
    test_run_case_id       UUID        NOT NULL REFERENCES test_run_cases,
    attempt_number         INTEGER     NOT NULL CHECK (attempt_number BETWEEN 1 AND 3),
    status                 VARCHAR(20) NOT NULL CHECK (status IN ('RUNNING', 'PASSED', 'FAILED', 'ERROR', 'SKIPPED', 'TIMED_OUT', 'CANCELLED')),
    started_at             TIMESTAMPTZ NOT NULL,
    completed_at           TIMESTAMPTZ,
    duration_ms            BIGINT,
    error_type             VARCHAR(120),
    error_message_redacted TEXT,
    -- Counts and flags for the later classification. Never page content.
    failure_signals        JSONB,
    CONSTRAINT uq_attempt UNIQUE (test_run_case_id, attempt_number),
    CONSTRAINT attempt_completed_when_final CHECK ((status = 'RUNNING') = (completed_at IS NULL))
);

CREATE TABLE test_step_results (
    id                     UUID PRIMARY KEY,
    attempt_id             UUID         NOT NULL REFERENCES test_case_attempts,
    step_key               VARCHAR(32)  NOT NULL,
    sequence_no            INTEGER      NOT NULL,
    action                 VARCHAR(40)  NOT NULL,
    status                 VARCHAR(20)  NOT NULL CHECK (status IN ('PASSED', 'FAILED', 'ERROR', 'SKIPPED', 'TIMED_OUT', 'CANCELLED')),
    started_at             TIMESTAMPTZ  NOT NULL,
    duration_ms            BIGINT       NOT NULL,
    expected_summary       TEXT,
    actual_summary         TEXT,
    error_type             VARCHAR(120),
    error_message_redacted TEXT,
    locator_match_count    INTEGER,
    CONSTRAINT uq_step_result UNIQUE (attempt_id, sequence_no)
);

CREATE TABLE artifacts (
    id               UUID PRIMARY KEY,
    workspace_id     UUID         NOT NULL REFERENCES workspaces,
    project_id       UUID         NOT NULL REFERENCES projects,
    test_run_id      UUID         NOT NULL REFERENCES test_runs,
    test_run_case_id UUID         NOT NULL REFERENCES test_run_cases,
    attempt_id       UUID         NOT NULL REFERENCES test_case_attempts,
    step_key         VARCHAR(32),
    sequence_no      INTEGER      NOT NULL,
    artifact_type    VARCHAR(40)  NOT NULL CHECK (artifact_type IN ('SCREENSHOT', 'TRACE_ZIP', 'CONSOLE_LOG', 'NETWORK_SUMMARY')),
    state            VARCHAR(20)  NOT NULL CHECK (state IN ('STORED', 'DISCARDED', 'UPLOAD_FAILED', 'NOT_CAPTURED')),
    scan_status      VARCHAR(20)  NOT NULL CHECK (scan_status IN ('PASSED', 'SECRET_FOUND', 'SCAN_ERROR', 'NOT_SCANNED')),
    reason_code      VARCHAR(40),
    object_key       TEXT         UNIQUE,
    file_name        VARCHAR(255) NOT NULL,
    content_type     VARCHAR(120),
    size_bytes       BIGINT,
    sha256           VARCHAR(80),
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- A file can be offered only when it was scanned and really stored.
    CONSTRAINT stored_means_scanned CHECK ((state = 'STORED') = (object_key IS NOT NULL)
        AND (state <> 'STORED' OR (scan_status = 'PASSED' AND content_type IS NOT NULL AND size_bytes IS NOT NULL AND sha256 IS NOT NULL AND reason_code IS NULL))
        AND (state = 'STORED' OR reason_code IS NOT NULL))
);
CREATE INDEX idx_artifact_attempt ON artifacts (attempt_id);
CREATE INDEX idx_artifact_run ON artifacts (workspace_id, test_run_id);

-- What was run never changes, and a finished run is never reopened.
CREATE FUNCTION protect_test_run() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    moving CONSTANT TEXT[] := ARRAY['status', 'error_code', 'worker_id', 'worker_version', 'target_build_label', 'lease_expires_at', 'completion',
        'cancel_requested_at', 'cancel_requested_by', 'started_at', 'completed_at', 'duration_ms'];
BEGIN
    IF TG_OP = 'DELETE' OR OLD.completed_at IS NOT NULL OR to_jsonb(NEW) - moving IS DISTINCT FROM to_jsonb(OLD) - moving THEN
        RAISE EXCEPTION 'this test run is permanent' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER test_run_is_permanent BEFORE UPDATE OR DELETE ON test_runs FOR EACH ROW EXECUTE FUNCTION protect_test_run();

CREATE FUNCTION protect_finished_result() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' OR OLD.completed_at IS NOT NULL THEN
        RAISE EXCEPTION 'this test result is permanent' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER attempt_is_permanent BEFORE UPDATE OR DELETE ON test_case_attempts FOR EACH ROW EXECUTE FUNCTION protect_finished_result();
CREATE TRIGGER step_result_is_permanent BEFORE UPDATE OR DELETE ON test_step_results FOR EACH ROW EXECUTE FUNCTION forbid_change();
CREATE TRIGGER artifact_is_permanent BEFORE UPDATE OR DELETE ON artifacts FOR EACH ROW EXECUTE FUNCTION forbid_change();
