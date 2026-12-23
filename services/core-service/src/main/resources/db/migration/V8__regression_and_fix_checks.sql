-- M9: regression runs, and what a person decided about the fix of a bug.

ALTER TABLE test_runs DROP CONSTRAINT test_runs_trigger_type_check,
    ADD CONSTRAINT test_runs_trigger_type_check CHECK (trigger_type IN ('MANUAL', 'RERUN', 'REGRESSION'));

-- A bug without a test can still name its requirement. With a test, it is the requirement of that test.
ALTER TABLE bug_reports ADD COLUMN requirement_id UUID REFERENCES requirements;
UPDATE bug_reports b SET requirement_id = t.requirement_id FROM test_cases t WHERE t.id = b.test_case_id;
CREATE INDEX idx_bug_requirement ON bug_reports (requirement_id);

CREATE OR REPLACE FUNCTION protect_bug() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.investigation_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM investigations i WHERE i.id = NEW.investigation_id AND i.status = 'REVIEWED'
                AND i.workspace_id = NEW.workspace_id AND i.project_id = NEW.project_id AND i.test_run_case_id = NEW.test_run_case_id) THEN
            RAISE EXCEPTION 'a bug needs a reviewed investigation of the same result' USING ERRCODE = 'restrict_violation';
        END IF;
        IF NEW.requirement_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM requirements r WHERE r.id = NEW.requirement_id AND r.project_id = NEW.project_id) THEN
            RAISE EXCEPTION 'the requirement of a bug must be in its project' USING ERRCODE = 'restrict_violation';
        END IF;
    ELSIF TG_OP = 'DELETE' OR (NEW.id, NEW.display_key, NEW.workspace_id, NEW.project_id, NEW.test_case_id, NEW.test_case_version_id, NEW.test_run_id, NEW.test_run_case_id, NEW.investigation_id, NEW.requirement_id, NEW.created_by, NEW.created_at)
           IS DISTINCT FROM (OLD.id, OLD.display_key, OLD.workspace_id, OLD.project_id, OLD.test_case_id, OLD.test_case_version_id, OLD.test_run_id, OLD.test_run_case_id, OLD.investigation_id, OLD.requirement_id, OLD.created_by, OLD.created_at) THEN
        RAISE EXCEPTION 'the origin of a bug is permanent' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END $$;

-- Why a run was started and why each of its tests was recommended, as the person saw it.
CREATE TABLE regression_runs (
    test_run_id     UUID PRIMARY KEY REFERENCES test_runs,
    workspace_id    UUID        NOT NULL REFERENCES workspaces,
    project_id      UUID        NOT NULL REFERENCES projects,
    source_type     VARCHAR(20) NOT NULL CHECK (source_type IN ('BUG', 'REQUIREMENT', 'TEST_CASE')),
    bug_id          UUID        REFERENCES bug_reports,
    -- The resolution this run checks. After a reopening and a new fix, older runs no longer count.
    bug_resolved_at TIMESTAMPTZ,
    requirement_id  UUID        REFERENCES requirements,
    test_case_id    UUID        REFERENCES test_cases,
    reasons         JSONB       NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT one_source CHECK (num_nonnulls(bug_id, requirement_id, test_case_id) = 1 AND (source_type = 'BUG') = (bug_id IS NOT NULL) AND (source_type = 'REQUIREMENT') = (requirement_id IS NOT NULL)),
    CONSTRAINT bug_names_its_resolution CHECK ((bug_id IS NULL) = (bug_resolved_at IS NULL))
);
CREATE INDEX idx_regression_bug ON regression_runs (bug_id, created_at DESC);

CREATE FUNCTION regression_run_fits() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM test_runs r WHERE r.id = NEW.test_run_id AND r.trigger_type = 'REGRESSION' AND r.workspace_id = NEW.workspace_id AND r.project_id = NEW.project_id)
        OR NEW.bug_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM bug_reports b WHERE b.id = NEW.bug_id AND b.project_id = NEW.project_id AND b.status = 'RESOLVED' AND b.resolved_at = NEW.bug_resolved_at)
        OR NEW.requirement_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM requirements q WHERE q.id = NEW.requirement_id AND q.project_id = NEW.project_id)
        OR NEW.test_case_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM test_cases t WHERE t.id = NEW.test_case_id AND t.project_id = NEW.project_id) THEN
        RAISE EXCEPTION 'a regression run must fit its source' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER regression_run_needs_its_source BEFORE INSERT ON regression_runs FOR EACH ROW EXECUTE FUNCTION regression_run_fits();
CREATE TRIGGER regression_run_is_permanent BEFORE UPDATE OR DELETE ON regression_runs FOR EACH ROW EXECUTE FUNCTION forbid_change();

-- The decision of a person about one regression run. Nothing writes here by itself.
CREATE TABLE fix_verifications (
    id              UUID PRIMARY KEY,
    bug_id          UUID        NOT NULL REFERENCES bug_reports,
    test_run_id     UUID        NOT NULL UNIQUE REFERENCES regression_runs,
    bug_resolved_at TIMESTAMPTZ NOT NULL,
    -- What the results showed at that moment, worked out from the stored results.
    evidence        VARCHAR(20) NOT NULL CHECK (evidence IN ('PASSED', 'FAILED', 'INCONCLUSIVE')),
    outcome         VARCHAR(20) NOT NULL CHECK (outcome IN ('VERIFIED', 'FAILED', 'UNRESOLVED')),
    note            VARCHAR(900),
    decided_by      UUID        NOT NULL REFERENCES users,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT only_a_pass_verifies CHECK (outcome <> 'VERIFIED' OR evidence = 'PASSED'),
    CONSTRAINT anything_else_needs_a_reason CHECK (outcome = 'VERIFIED' OR note IS NOT NULL)
);
CREATE INDEX idx_fix_bug ON fix_verifications (bug_id, created_at DESC);

CREATE FUNCTION fix_verification_fits() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM regression_runs g JOIN test_runs r ON r.id = g.test_run_id JOIN bug_reports b ON b.id = g.bug_id
            WHERE g.test_run_id = NEW.test_run_id AND g.bug_id = NEW.bug_id AND r.completed_at IS NOT NULL
                AND b.status = 'RESOLVED' AND b.resolved_at = NEW.bug_resolved_at AND g.bug_resolved_at = NEW.bug_resolved_at
                AND (NEW.outcome <> 'VERIFIED' OR r.status = 'PASSED'
                    AND NOT EXISTS (SELECT 1 FROM test_run_cases c WHERE c.test_run_id = r.id AND (c.status <> 'PASSED' OR c.passed_on_retry))
                    AND (b.test_case_id IS NULL OR EXISTS (SELECT 1 FROM test_run_cases c WHERE c.test_run_id = r.id AND c.test_case_id = b.test_case_id)))) THEN
        RAISE EXCEPTION 'the results do not allow this decision about the fix' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER fix_verification_needs_its_run BEFORE INSERT ON fix_verifications FOR EACH ROW EXECUTE FUNCTION fix_verification_fits();
CREATE TRIGGER fix_verification_is_permanent BEFORE UPDATE OR DELETE ON fix_verifications FOR EACH ROW EXECUTE FUNCTION forbid_change();
