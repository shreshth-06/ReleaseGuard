-- M3: accounts, workspaces, audit, projects, environments and requirements.

CREATE FUNCTION forbid_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% rows are permanent', TG_TABLE_NAME USING ERRCODE = 'restrict_violation';
END $$;

CREATE TABLE workspaces (
    id                   UUID PRIMARY KEY,
    name                 VARCHAR(80)  NOT NULL CHECK (char_length(name) >= 3),
    slug                 VARCHAR(80)  NOT NULL CONSTRAINT uq_workspace_slug UNIQUE,
    timezone             VARCHAR(64)  NOT NULL,
    run_timeout_minutes  INTEGER      NOT NULL DEFAULT 15 CHECK (run_timeout_minutes BETWEEN 1 AND 30),
    step_timeout_seconds INTEGER      NOT NULL DEFAULT 15 CHECK (step_timeout_seconds BETWEEN 1 AND 60),
    created_at           TIMESTAMPTZ  NOT NULL,
    updated_at           TIMESTAMPTZ  NOT NULL,
    version              BIGINT       NOT NULL DEFAULT 0
);

CREATE TABLE users (
    id                 UUID PRIMARY KEY,
    email              VARCHAR(254) NOT NULL CONSTRAINT uq_user_email UNIQUE CHECK (email = lower(email)),
    display_name       VARCHAR(120) NOT NULL,
    password_hash      VARCHAR(255) NOT NULL,
    -- Goes up when the password changes, which ends every older session.
    credential_version INTEGER      NOT NULL DEFAULT 1,
    -- INVITED: holds a temporary password and must replace it before doing anything else.
    status             VARCHAR(20)  NOT NULL CHECK (status IN ('ACTIVE', 'INVITED', 'DISABLED')),
    last_login_at      TIMESTAMPTZ,
    created_at         TIMESTAMPTZ  NOT NULL,
    updated_at         TIMESTAMPTZ  NOT NULL
);

CREATE TABLE workspace_memberships (
    id           UUID PRIMARY KEY,
    workspace_id UUID        NOT NULL REFERENCES workspaces,
    user_id      UUID        NOT NULL REFERENCES users,
    role         VARCHAR(20) NOT NULL CHECK (role IN ('ADMIN', 'QA_LEAD', 'QA_ENGINEER', 'DEVELOPER', 'VIEWER')),
    status       VARCHAR(20) NOT NULL CHECK (status IN ('ACTIVE', 'REVOKED')),
    created_at   TIMESTAMPTZ NOT NULL,
    updated_at   TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_membership UNIQUE (workspace_id, user_id)
);
CREATE INDEX idx_membership_user ON workspace_memberships (user_id);

CREATE TABLE audit_events (
    id             UUID PRIMARY KEY,
    workspace_id   UUID        NOT NULL REFERENCES workspaces,
    project_id     UUID,
    actor_id       UUID        NOT NULL REFERENCES users,
    entity_type    VARCHAR(40) NOT NULL,
    entity_id      UUID        NOT NULL,
    action         VARCHAR(60) NOT NULL,
    before_value   JSONB,
    after_value    JSONB,
    correlation_id UUID        NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_audit_workspace ON audit_events (workspace_id, created_at DESC);
CREATE INDEX idx_audit_entity ON audit_events (entity_id, created_at DESC);
CREATE INDEX idx_audit_project ON audit_events (project_id, created_at DESC);
CREATE TRIGGER audit_is_permanent BEFORE UPDATE OR DELETE ON audit_events FOR EACH ROW EXECUTE FUNCTION forbid_change();

CREATE TABLE projects (
    id                      UUID PRIMARY KEY,
    workspace_id            UUID         NOT NULL REFERENCES workspaces,
    project_key             VARCHAR(12)  NOT NULL CHECK (project_key ~ '^[A-Z0-9][A-Z0-9-]{0,10}[A-Z0-9]$'),
    name                    VARCHAR(80)  NOT NULL,
    description             VARCHAR(500) NOT NULL DEFAULT '',
    status                  VARCHAR(20)  NOT NULL CHECK (status IN ('ACTIVE', 'ARCHIVED', 'CONNECTION_ERROR')),
    owner_user_id           UUID         NOT NULL REFERENCES users,
    last_requirement_number INTEGER      NOT NULL DEFAULT 0,
    created_at              TIMESTAMPTZ  NOT NULL,
    updated_at              TIMESTAMPTZ  NOT NULL,
    archived_at             TIMESTAMPTZ,
    version                 BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_project_key UNIQUE (workspace_id, project_key)
);
CREATE UNIQUE INDEX uq_project_name ON projects (workspace_id, lower(name));
CREATE INDEX idx_project_list ON projects (workspace_id, status, updated_at DESC);

CREATE TABLE environments (
    id                     UUID PRIMARY KEY,
    project_id             UUID         NOT NULL REFERENCES projects,
    name                   VARCHAR(20)  NOT NULL CHECK (name IN ('DEVELOPMENT', 'QA', 'STAGING')),
    base_url               VARCHAR(300) NOT NULL,
    allowed_route_prefixes JSONB        NOT NULL,
    health_check_path      VARCHAR(500),
    browser                VARCHAR(20)  NOT NULL CHECK (browser = 'CHROMIUM'),
    status                 VARCHAR(20)  NOT NULL CHECK (status IN ('ACTIVE', 'DISABLED', 'CONNECTION_ERROR')),
    -- Names such as {"QA_PASSWORD": "env:RG_QA_PASSWORD"}. Never a value.
    credential_secret_refs JSONB        NOT NULL,
    configuration_version  INTEGER      NOT NULL,
    created_at             TIMESTAMPTZ  NOT NULL,
    updated_at             TIMESTAMPTZ  NOT NULL,
    version                BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_environment_name UNIQUE (project_id, name)
);

-- What each configuration version held, so a past run can always be explained.
CREATE TABLE environment_versions (
    id                     UUID PRIMARY KEY,
    environment_id         UUID         NOT NULL REFERENCES environments,
    configuration_version  INTEGER      NOT NULL,
    base_url               VARCHAR(300) NOT NULL,
    allowed_route_prefixes JSONB        NOT NULL,
    health_check_path      VARCHAR(500),
    credential_secret_refs JSONB        NOT NULL,
    created_by             UUID         NOT NULL REFERENCES users,
    created_at             TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_environment_version UNIQUE (environment_id, configuration_version)
);
CREATE TRIGGER environment_version_is_permanent BEFORE UPDATE OR DELETE ON environment_versions FOR EACH ROW EXECUTE FUNCTION forbid_change();

CREATE TABLE requirements (
    id                    UUID PRIMARY KEY,
    project_id            UUID         NOT NULL REFERENCES projects,
    display_key           VARCHAR(32)  NOT NULL,
    current_version       INTEGER      NOT NULL,
    title                 VARCHAR(120) NOT NULL,
    description           TEXT         NOT NULL CHECK (char_length(description) BETWEEN 25 AND 8000),
    priority              VARCHAR(20)  NOT NULL CHECK (priority IN ('CRITICAL', 'HIGH', 'MEDIUM', 'LOW')),
    status                VARCHAR(30)  NOT NULL CHECK (status IN ('DRAFT', 'READY_FOR_GENERATION', 'TESTS_GENERATED', 'IN_REVIEW', 'ACCEPTED')),
    criteria_count        INTEGER      NOT NULL CHECK (criteria_count BETWEEN 1 AND 30),
    -- Criterion numbers are never reused, even after a criterion is removed.
    last_criterion_number INTEGER      NOT NULL,
    created_by            UUID         NOT NULL REFERENCES users,
    created_at            TIMESTAMPTZ  NOT NULL,
    updated_at            TIMESTAMPTZ  NOT NULL,
    archived_at           TIMESTAMPTZ,
    version               BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_requirement_key UNIQUE (project_id, display_key)
);
CREATE INDEX idx_requirement_list ON requirements (project_id, created_at DESC, status);

CREATE TABLE requirement_versions (
    id               UUID PRIMARY KEY,
    requirement_id   UUID         NOT NULL REFERENCES requirements,
    version_number   INTEGER      NOT NULL,
    title            VARCHAR(120) NOT NULL,
    description      TEXT         NOT NULL,
    priority         VARCHAR(20)  NOT NULL,
    tags             JSONB        NOT NULL,
    source_reference VARCHAR(500),
    content_hash     VARCHAR(128) NOT NULL,
    created_by       UUID         NOT NULL REFERENCES users,
    created_at       TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_requirement_version UNIQUE (requirement_id, version_number)
);
CREATE TRIGGER requirement_version_is_permanent BEFORE UPDATE OR DELETE ON requirement_versions FOR EACH ROW EXECUTE FUNCTION forbid_change();

CREATE TABLE acceptance_criteria (
    id                     UUID PRIMARY KEY,
    requirement_version_id UUID          NOT NULL REFERENCES requirement_versions,
    criterion_key          VARCHAR(32)   NOT NULL CHECK (criterion_key ~ '^AC-[0-9]{2,3}$'),
    description            VARCHAR(1000) NOT NULL,
    sequence_no            INTEGER       NOT NULL CHECK (sequence_no BETWEEN 1 AND 30),
    CONSTRAINT uq_criterion_key UNIQUE (requirement_version_id, criterion_key),
    CONSTRAINT uq_criterion_sequence UNIQUE (requirement_version_id, sequence_no)
);
CREATE TRIGGER criterion_is_permanent BEFORE UPDATE OR DELETE ON acceptance_criteria FOR EACH ROW EXECUTE FUNCTION forbid_change();
