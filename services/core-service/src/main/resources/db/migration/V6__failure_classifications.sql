-- What QA Intelligence suggests about a failed result. Kept apart from the result, which it can never change.
CREATE TABLE failure_classifications (
    id                    UUID PRIMARY KEY,
    test_run_case_id      UUID        NOT NULL REFERENCES test_run_cases,
    attempt_number        INTEGER     NOT NULL CHECK (attempt_number BETWEEN 1 AND 3),
    status                VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED')),
    requested_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at          TIMESTAMPTZ,
    classification_id     UUID UNIQUE,
    category              VARCHAR(40) CHECK (category IN ('APPLICATION_BUG', 'TEST_SCRIPT_ERROR', 'ENVIRONMENT_FAILURE', 'NETWORK_FAILURE', 'UNKNOWN')),
    reason                VARCHAR(40),
    model_version         VARCHAR(100),
    model_score           NUMERIC(6, 5) CHECK (model_score BETWEEN 0 AND 1),
    is_low_confidence     BOOLEAN,
    signals               JSONB,
    input_feature_version VARCHAR(32),
    -- A fixed rule over the history, not the model.
    flaky_status          VARCHAR(30) CHECK (flaky_status IN ('INSUFFICIENT_HISTORY', 'CALCULATED')),
    comparable_runs       INTEGER CHECK (comparable_runs BETWEEN 0 AND 10),
    comparable_passes     INTEGER,
    comparable_failures   INTEGER,
    flaky_risk            NUMERIC(3, 2) CHECK (flaky_risk BETWEEN 0 AND 1),
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_classification UNIQUE (test_run_case_id, attempt_number),
    CONSTRAINT completed_means_answered CHECK ((status = 'COMPLETED') = (completed_at IS NOT NULL AND classification_id IS NOT NULL AND category IS NOT NULL
        AND model_version IS NOT NULL AND model_score IS NOT NULL AND is_low_confidence IS NOT NULL AND signals IS NOT NULL AND flaky_status IS NOT NULL AND comparable_runs IS NOT NULL)),
    CONSTRAINT risk_needs_history CHECK ((flaky_status = 'CALCULATED') = (flaky_risk IS NOT NULL) AND (flaky_status <> 'CALCULATED' OR comparable_runs >= 5))
);
CREATE INDEX idx_classification_pending ON failure_classifications (requested_at) WHERE status = 'PENDING';
-- The latest runs of one approved version.
CREATE INDEX idx_run_case_version ON test_run_cases (test_case_version_id);

CREATE FUNCTION protect_classification() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' OR OLD.status = 'COMPLETED' OR (NEW.id, NEW.test_run_case_id, NEW.attempt_number) IS DISTINCT FROM (OLD.id, OLD.test_run_case_id, OLD.attempt_number) THEN
        RAISE EXCEPTION 'this classification is permanent' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER classification_is_permanent BEFORE UPDATE OR DELETE ON failure_classifications FOR EACH ROW EXECUTE FUNCTION protect_classification();
