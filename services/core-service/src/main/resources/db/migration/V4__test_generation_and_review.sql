-- M5: AI test generation, test cases and their human review.

ALTER TABLE projects ADD COLUMN last_test_case_number INTEGER NOT NULL DEFAULT 0;

CREATE TABLE generation_jobs (
    id                  UUID PRIMARY KEY,
    workspace_id        UUID         NOT NULL REFERENCES workspaces,
    requirement_id      UUID         NOT NULL REFERENCES requirements,
    requirement_version INTEGER      NOT NULL,
    snapshot_id         UUID         NOT NULL REFERENCES discovery_snapshots,
    status              VARCHAR(20)  NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    -- Fixed when the job is asked for. A Core with another provider never runs it.
    provider            VARCHAR(40)  NOT NULL,
    model               VARCHAR(120) NOT NULL,
    simulated           BOOLEAN      NOT NULL,
    prompt_version      VARCHAR(40)  NOT NULL,
    focus               JSONB        NOT NULL,
    scenario_count      VARCHAR(20)  NOT NULL CHECK (scenario_count IN ('3_TO_5', '5_TO_8', '8_TO_12')),
    guidance            VARCHAR(1500) NOT NULL,
    refused             JSONB        NOT NULL DEFAULT '[]',
    error_code          VARCHAR(80),
    requested_by        UUID         NOT NULL REFERENCES users,
    correlation_id      UUID         NOT NULL,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    started_at          TIMESTAMPTZ,
    -- A Core that stops in the middle must not leave a job running for ever.
    expires_at          TIMESTAMPTZ  NOT NULL,
    completed_at        TIMESTAMPTZ,
    FOREIGN KEY (requirement_id, requirement_version) REFERENCES requirement_versions (requirement_id, version_number),
    CONSTRAINT fake_means_simulated CHECK (simulated = (provider = 'fake')),
    CONSTRAINT job_completed_when_final CHECK ((status IN ('QUEUED', 'RUNNING')) = (completed_at IS NULL))
);
CREATE UNIQUE INDEX uq_one_open_generation ON generation_jobs (requirement_id) WHERE status IN ('QUEUED', 'RUNNING');
CREATE INDEX idx_generation_open ON generation_jobs (created_at) WHERE status IN ('QUEUED', 'RUNNING');
CREATE INDEX idx_generation_limits ON generation_jobs (workspace_id, created_at);
CREATE INDEX idx_generation_requirement ON generation_jobs (requirement_id, created_at DESC);

-- One row per request to a provider. Never the prompt, the answer or a key.
CREATE TABLE ai_calls (
    id                 UUID PRIMARY KEY,
    workspace_id       UUID         NOT NULL REFERENCES workspaces,
    generation_job_id  UUID         REFERENCES generation_jobs,
    use_case           VARCHAR(40)  NOT NULL,
    provider           VARCHAR(40)  NOT NULL,
    model              VARCHAR(120) NOT NULL,
    simulated          BOOLEAN      NOT NULL,
    prompt_version     VARCHAR(40)  NOT NULL,
    request_id         VARCHAR(200),
    input_tokens       INTEGER,
    output_tokens      INTEGER,
    estimated_cost_usd NUMERIC(12, 6),
    outcome            VARCHAR(80)  NOT NULL,
    latency_ms         BIGINT       NOT NULL,
    correlation_id     UUID         NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT fake_calls_are_free CHECK (NOT simulated OR estimated_cost_usd IS NULL)
);
CREATE INDEX idx_ai_calls_workspace ON ai_calls (workspace_id, created_at);
CREATE INDEX idx_ai_calls_job ON ai_calls (generation_job_id);

CREATE TABLE test_cases (
    id                     UUID PRIMARY KEY,
    project_id             UUID        NOT NULL REFERENCES projects,
    requirement_id         UUID        REFERENCES requirements,
    generation_job_id      UUID        REFERENCES generation_jobs,
    display_key            VARCHAR(32) NOT NULL,
    current_version_number INTEGER     NOT NULL,
    status                 VARCHAR(20) NOT NULL CHECK (status IN ('DRAFT', 'NEEDS_REVIEW', 'NEEDS_INPUT', 'APPROVED', 'REJECTED', 'ARCHIVED')),
    created_source         VARCHAR(20) NOT NULL CHECK (created_source IN ('AI', 'MANUAL', 'IMPORTED')),
    created_by             UUID        NOT NULL REFERENCES users,
    created_at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    archived_at            TIMESTAMPTZ,
    version                BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT uq_test_case_key UNIQUE (project_id, display_key),
    CONSTRAINT archived_has_a_time CHECK ((status = 'ARCHIVED') = (archived_at IS NOT NULL)),
    CONSTRAINT ai_has_a_job CHECK ((created_source = 'AI') = (generation_job_id IS NOT NULL))
);
CREATE INDEX idx_test_case_list ON test_cases (project_id, status, updated_at DESC);
CREATE INDEX idx_test_case_requirement ON test_cases (requirement_id);

CREATE TABLE test_case_versions (
    id                     UUID PRIMARY KEY,
    test_case_id           UUID         NOT NULL REFERENCES test_cases,
    version_number         INTEGER      NOT NULL,
    requirement_version_id UUID         REFERENCES requirement_versions,
    environment_id         UUID         NOT NULL REFERENCES environments,
    title                  VARCHAR(160) NOT NULL,
    objective              TEXT         NOT NULL,
    test_type              VARCHAR(20)  NOT NULL CHECK (test_type IN ('FUNCTIONAL', 'NEGATIVE', 'EDGE', 'VALIDATION', 'REGRESSION', 'EXPLORATORY')),
    priority               VARCHAR(20)  NOT NULL CHECK (priority IN ('CRITICAL', 'HIGH', 'MEDIUM', 'LOW')),
    preconditions          JSONB        NOT NULL DEFAULT '[]',
    data_requirements      JSONB        NOT NULL DEFAULT '[]',
    plan_schema_version    INTEGER      NOT NULL,
    plan_json              JSONB        NOT NULL,
    questions              JSONB        NOT NULL DEFAULT '[]',
    status                 VARCHAR(20)  NOT NULL CHECK (status IN ('DRAFT', 'NEEDS_REVIEW', 'NEEDS_INPUT', 'APPROVED', 'REJECTED')),
    content_hash           VARCHAR(128) NOT NULL,
    -- The steps alone, without keys and times. Equal means the same test.
    fingerprint            VARCHAR(128) NOT NULL,
    approved_by            UUID         REFERENCES users,
    approved_at            TIMESTAMPTZ,
    rejected_by            UUID         REFERENCES users,
    rejected_at            TIMESTAMPTZ,
    rejection_reason       VARCHAR(500),
    created_by             UUID         NOT NULL REFERENCES users,
    created_at             TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_test_case_version UNIQUE (test_case_id, version_number),
    CONSTRAINT approval_names_a_person CHECK ((status = 'APPROVED') = (approved_by IS NOT NULL AND approved_at IS NOT NULL)),
    CONSTRAINT rejection_names_a_reason CHECK ((status = 'REJECTED') = (rejected_by IS NOT NULL AND rejected_at IS NOT NULL AND rejection_reason IS NOT NULL))
);

CREATE TABLE test_case_criteria (
    test_case_version_id    UUID NOT NULL REFERENCES test_case_versions,
    acceptance_criterion_id UUID NOT NULL REFERENCES acceptance_criteria,
    PRIMARY KEY (test_case_version_id, acceptance_criterion_id)
);
CREATE INDEX idx_criterion_tests ON test_case_criteria (acceptance_criterion_id);

CREATE TABLE test_steps (
    id                   UUID PRIMARY KEY,
    test_case_version_id UUID        NOT NULL REFERENCES test_case_versions,
    step_key             VARCHAR(32) NOT NULL,
    sequence_no          INTEGER     NOT NULL,
    action_type          VARCHAR(40) NOT NULL,
    step_json            JSONB       NOT NULL,
    CONSTRAINT uq_step_sequence UNIQUE (test_case_version_id, sequence_no)
);

-- The content of a version never changes, and a decision is never undone. An edit makes a new version.
CREATE FUNCTION protect_test_case_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' OR OLD.status IN ('APPROVED', 'REJECTED')
        OR to_jsonb(NEW) - ARRAY['status', 'approved_by', 'approved_at', 'rejected_by', 'rejected_at', 'rejection_reason']
           IS DISTINCT FROM to_jsonb(OLD) - ARRAY['status', 'approved_by', 'approved_at', 'rejected_by', 'rejected_at', 'rejection_reason'] THEN
        RAISE EXCEPTION 'test_case_versions content is permanent' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER test_case_version_is_permanent BEFORE UPDATE OR DELETE ON test_case_versions FOR EACH ROW EXECUTE FUNCTION protect_test_case_version();
CREATE TRIGGER test_step_is_permanent BEFORE UPDATE OR DELETE ON test_steps FOR EACH ROW EXECUTE FUNCTION forbid_change();
CREATE TRIGGER test_case_criterion_is_permanent BEFORE UPDATE OR DELETE ON test_case_criteria FOR EACH ROW EXECUTE FUNCTION forbid_change();
CREATE TRIGGER ai_call_is_permanent BEFORE UPDATE OR DELETE ON ai_calls FOR EACH ROW EXECUTE FUNCTION forbid_change();

-- Steps or criteria cannot be added to a version once it is decided.
CREATE FUNCTION only_open_test_case_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM test_case_versions WHERE id = NEW.test_case_version_id AND status IN ('APPROVED', 'REJECTED')) THEN
        RAISE EXCEPTION 'this test case version is already decided' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER test_step_needs_open_version BEFORE INSERT ON test_steps FOR EACH ROW EXECUTE FUNCTION only_open_test_case_version();
CREATE TRIGGER test_case_criterion_needs_open_version BEFORE INSERT ON test_case_criteria FOR EACH ROW EXECUTE FUNCTION only_open_test_case_version();
