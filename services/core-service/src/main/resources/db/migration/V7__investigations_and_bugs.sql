-- M8: AI investigation of failed results, its human review, and bug reports.

ALTER TABLE projects ADD COLUMN last_investigation_number INTEGER NOT NULL DEFAULT 0, ADD COLUMN last_bug_number INTEGER NOT NULL DEFAULT 0;

-- Also the job: Core takes rows that are CLASSIFIED. What the AI proposed and what a person decided are kept apart.
CREATE TABLE investigations (
    id                        UUID PRIMARY KEY,
    display_key               VARCHAR(32)  NOT NULL,
    workspace_id              UUID         NOT NULL REFERENCES workspaces,
    project_id                UUID         NOT NULL REFERENCES projects,
    test_run_case_id          UUID         NOT NULL REFERENCES test_run_cases,
    -- The try that is investigated: always the last one.
    attempt_number            INTEGER      NOT NULL CHECK (attempt_number BETWEEN 1 AND 3),
    failure_classification_id UUID         REFERENCES failure_classifications,
    status                    VARCHAR(30)  NOT NULL CHECK (status IN ('PENDING_CLASSIFICATION', 'CLASSIFIED', 'ANALYSIS_PENDING', 'READY_FOR_REVIEW', 'REVIEWED', 'DISMISSED', 'FAILED')),
    -- Fixed when it is asked for. A Core with another provider never runs it.
    provider                  VARCHAR(80)  NOT NULL,
    model                     VARCHAR(120) NOT NULL,
    simulated                 BOOLEAN      NOT NULL,
    prompt_version            VARCHAR(32)  NOT NULL,
    -- The numbered list that the AI was given, word for word.
    evidence                  JSONB,
    summary                   TEXT,
    analysis_json             JSONB,
    error_code                VARCHAR(80),
    requested_by              UUID         NOT NULL REFERENCES users,
    correlation_id            UUID         NOT NULL,
    created_at                TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at                TIMESTAMPTZ  NOT NULL,
    completed_at              TIMESTAMPTZ,
    -- The decision of a person, for both REVIEWED and DISMISSED.
    reviewed_by               UUID         REFERENCES users,
    reviewed_at               TIMESTAMPTZ,
    dismiss_reason            VARCHAR(500),
    cause_confirmed           BOOLEAN      NOT NULL DEFAULT false,
    confirmed_category        VARCHAR(40)  CHECK (confirmed_category IN ('APPLICATION_BUG', 'TEST_SCRIPT_ERROR', 'ENVIRONMENT_FAILURE', 'NETWORK_FAILURE')),
    conclusion                VARCHAR(2000),
    version                   BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_investigation_key UNIQUE (workspace_id, display_key),
    CONSTRAINT fake_means_simulated CHECK (simulated = (provider = 'fake')),
    CONSTRAINT ready_means_analysed CHECK ((analysis_json IS NULL) = (summary IS NULL) AND (analysis_json IS NULL OR evidence IS NOT NULL)
        AND (status NOT IN ('READY_FOR_REVIEW', 'REVIEWED') OR analysis_json IS NOT NULL)
        AND (status NOT IN ('PENDING_CLASSIFICATION', 'CLASSIFIED', 'ANALYSIS_PENDING', 'FAILED') OR analysis_json IS NULL)),
    CONSTRAINT failed_has_a_reason CHECK (status <> 'FAILED' OR error_code IS NOT NULL),
    CONSTRAINT decision_names_a_person CHECK ((status IN ('REVIEWED', 'DISMISSED')) = (reviewed_by IS NOT NULL) AND (reviewed_by IS NULL) = (reviewed_at IS NULL)),
    CONSTRAINT dismissal_has_a_reason CHECK ((status = 'DISMISSED') = (dismiss_reason IS NOT NULL)),
    CONSTRAINT only_a_review_confirms CHECK ((NOT cause_confirmed AND confirmed_category IS NULL) OR (status = 'REVIEWED' AND cause_confirmed AND confirmed_category IS NOT NULL AND conclusion IS NOT NULL))
);
-- One at a time for each result. A decided one stays as history.
CREATE UNIQUE INDEX uq_one_open_investigation ON investigations (test_run_case_id) WHERE status NOT IN ('REVIEWED', 'DISMISSED');
CREATE INDEX idx_investigation_queue ON investigations (workspace_id, status, created_at DESC);
CREATE INDEX idx_investigation_result ON investigations (test_run_case_id);
CREATE INDEX idx_investigation_open ON investigations (created_at) WHERE status IN ('PENDING_CLASSIFICATION', 'CLASSIFIED', 'ANALYSIS_PENDING');

CREATE FUNCTION protect_investigation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' OR OLD.status IN ('REVIEWED', 'DISMISSED')
        OR (NEW.id, NEW.display_key, NEW.workspace_id, NEW.project_id, NEW.test_run_case_id, NEW.attempt_number, NEW.created_at)
           IS DISTINCT FROM (OLD.id, OLD.display_key, OLD.workspace_id, OLD.project_id, OLD.test_run_case_id, OLD.attempt_number, OLD.created_at)
        OR (OLD.analysis_json IS NOT NULL AND (NEW.analysis_json, NEW.evidence, NEW.summary, NEW.provider, NEW.model) IS DISTINCT FROM (OLD.analysis_json, OLD.evidence, OLD.summary, OLD.provider, OLD.model)) THEN
        RAISE EXCEPTION 'this investigation is permanent' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER investigation_is_permanent BEFORE UPDATE OR DELETE ON investigations FOR EACH ROW EXECUTE FUNCTION protect_investigation();

-- One row per request that counts against the limits: the first one and every retry.
CREATE TABLE investigation_requests (
    id               UUID PRIMARY KEY,
    investigation_id UUID        NOT NULL REFERENCES investigations,
    workspace_id     UUID        NOT NULL REFERENCES workspaces,
    requested_by     UUID        NOT NULL REFERENCES users,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_investigation_limits ON investigation_requests (workspace_id, created_at);
CREATE TRIGGER investigation_request_is_permanent BEFORE UPDATE OR DELETE ON investigation_requests FOR EACH ROW EXECUTE FUNCTION forbid_change();

ALTER TABLE ai_calls ADD COLUMN investigation_id UUID REFERENCES investigations,
    ADD CONSTRAINT call_has_one_job CHECK (generation_job_id IS NULL OR investigation_id IS NULL);
CREATE INDEX idx_ai_calls_investigation ON ai_calls (investigation_id);

CREATE TABLE bug_reports (
    id                   UUID PRIMARY KEY,
    display_key          VARCHAR(32)  NOT NULL,
    workspace_id         UUID         NOT NULL REFERENCES workspaces,
    project_id           UUID         NOT NULL REFERENCES projects,
    test_case_id         UUID         REFERENCES test_cases,
    test_case_version_id UUID         REFERENCES test_case_versions,
    test_run_id          UUID         REFERENCES test_runs,
    test_run_case_id     UUID         REFERENCES test_run_cases,
    investigation_id     UUID         UNIQUE REFERENCES investigations,
    title                VARCHAR(180) NOT NULL,
    severity             VARCHAR(20)  NOT NULL CHECK (severity IN ('CRITICAL', 'HIGH', 'MEDIUM', 'LOW')),
    priority             VARCHAR(20)  NOT NULL CHECK (priority IN ('CRITICAL', 'HIGH', 'MEDIUM', 'LOW')),
    status               VARCHAR(20)  NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'IN_PROGRESS', 'RESOLVED', 'CLOSED')),
    observed_behaviour   TEXT         NOT NULL,
    expected_behaviour   TEXT,
    reproduction_steps   JSONB        NOT NULL CHECK (jsonb_array_length(reproduction_steps) BETWEEN 1 AND 30),
    environment_snapshot JSONB,
    assignee_user_id     UUID         REFERENCES users,
    created_by           UUID         NOT NULL REFERENCES users,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT now(),
    resolved_at          TIMESTAMPTZ,
    closed_at            TIMESTAMPTZ,
    version              BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_bug_key UNIQUE (workspace_id, display_key),
    CONSTRAINT result_names_its_run_and_test CHECK (test_run_case_id IS NULL OR (test_run_id IS NOT NULL AND test_case_id IS NOT NULL AND test_case_version_id IS NOT NULL AND expected_behaviour IS NOT NULL)),
    CONSTRAINT investigation_needs_a_result CHECK (investigation_id IS NULL OR test_run_case_id IS NOT NULL),
    CONSTRAINT closed_has_a_time CHECK ((status = 'CLOSED') = (closed_at IS NOT NULL))
);
CREATE INDEX idx_bug_list ON bug_reports (workspace_id, status, priority);
CREATE INDEX idx_bug_project ON bug_reports (project_id, updated_at DESC);
CREATE INDEX idx_bug_result ON bug_reports (test_run_case_id);
CREATE INDEX idx_bug_test ON bug_reports (test_case_id);

-- A draft of the AI becomes a bug only after a person has reviewed the investigation.
CREATE FUNCTION protect_bug() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.investigation_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM investigations i WHERE i.id = NEW.investigation_id AND i.status = 'REVIEWED'
                AND i.workspace_id = NEW.workspace_id AND i.project_id = NEW.project_id AND i.test_run_case_id = NEW.test_run_case_id) THEN
            RAISE EXCEPTION 'a bug needs a reviewed investigation of the same result' USING ERRCODE = 'restrict_violation';
        END IF;
    ELSIF TG_OP = 'DELETE' OR (NEW.id, NEW.display_key, NEW.workspace_id, NEW.project_id, NEW.test_case_id, NEW.test_case_version_id, NEW.test_run_id, NEW.test_run_case_id, NEW.investigation_id, NEW.created_by, NEW.created_at)
           IS DISTINCT FROM (OLD.id, OLD.display_key, OLD.workspace_id, OLD.project_id, OLD.test_case_id, OLD.test_case_version_id, OLD.test_run_id, OLD.test_run_case_id, OLD.investigation_id, OLD.created_by, OLD.created_at) THEN
        RAISE EXCEPTION 'the origin of a bug is permanent' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER bug_origin_is_permanent BEFORE INSERT OR UPDATE OR DELETE ON bug_reports FOR EACH ROW EXECUTE FUNCTION protect_bug();

CREATE TABLE bug_status_history (
    id         UUID PRIMARY KEY,
    bug_id     UUID        NOT NULL REFERENCES bug_reports,
    old_status VARCHAR(20),
    new_status VARCHAR(20) NOT NULL,
    actor_id   UUID        NOT NULL REFERENCES users,
    note       VARCHAR(1000),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX idx_bug_history ON bug_status_history (bug_id, created_at);
CREATE TRIGGER bug_history_is_permanent BEFORE UPDATE OR DELETE ON bug_status_history FOR EACH ROW EXECUTE FUNCTION forbid_change();

CREATE TABLE bug_notes (
    id         UUID PRIMARY KEY,
    bug_id     UUID          NOT NULL REFERENCES bug_reports,
    author_id  UUID          NOT NULL REFERENCES users,
    text       VARCHAR(2000) NOT NULL,
    created_at TIMESTAMPTZ   NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX idx_bug_notes ON bug_notes (bug_id, created_at);
CREATE TRIGGER bug_note_is_permanent BEFORE UPDATE OR DELETE ON bug_notes FOR EACH ROW EXECUTE FUNCTION forbid_change();

CREATE TABLE bug_evidence (
    bug_id      UUID NOT NULL REFERENCES bug_reports,
    artifact_id UUID NOT NULL REFERENCES artifacts,
    PRIMARY KEY (bug_id, artifact_id)
);
CREATE FUNCTION bug_evidence_of_its_run() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM bug_reports b JOIN artifacts a ON a.test_run_id = b.test_run_id WHERE b.id = NEW.bug_id AND a.id = NEW.artifact_id) THEN
        RAISE EXCEPTION 'evidence must come from the run of the bug' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER bug_evidence_needs_its_run BEFORE INSERT ON bug_evidence FOR EACH ROW EXECUTE FUNCTION bug_evidence_of_its_run();
CREATE TRIGGER bug_evidence_is_permanent BEFORE UPDATE OR DELETE ON bug_evidence FOR EACH ROW EXECUTE FUNCTION forbid_change();
