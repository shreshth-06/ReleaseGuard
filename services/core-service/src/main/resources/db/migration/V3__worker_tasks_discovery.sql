-- M4: work sent to the Browser Worker, and what it found on the approved pages.

CREATE TABLE worker_tasks (
    id                  UUID PRIMARY KEY,
    workspace_id        UUID        NOT NULL REFERENCES workspaces,
    environment_id      UUID        NOT NULL REFERENCES environments,
    type                VARCHAR(20) NOT NULL CHECK (type IN ('CONNECTION_CHECK', 'DISCOVERY')),
    status              VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    environment_version INTEGER     NOT NULL,
    diagnostic_code     VARCHAR(80),
    build_label         VARCHAR(120),
    requested_by        UUID        NOT NULL REFERENCES users,
    correlation_id      UUID        NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL,
    -- A Worker that never answers must not leave a task waiting for ever.
    expires_at          TIMESTAMPTZ NOT NULL,
    completed_at        TIMESTAMPTZ,
    CONSTRAINT completed_when_final CHECK ((status = 'PENDING') = (completed_at IS NULL))
);
CREATE INDEX idx_tasks_environment ON worker_tasks (environment_id, type, created_at DESC);
CREATE INDEX idx_tasks_waiting ON worker_tasks (expires_at) WHERE status = 'PENDING';
CREATE UNIQUE INDEX uq_one_waiting_task ON worker_tasks (environment_id, type) WHERE status = 'PENDING';

-- A discovery. Its ID is the snapshot ID in the event contract.
CREATE TABLE discovery_snapshots (
    id         UUID PRIMARY KEY,
    task_id    UUID        NOT NULL UNIQUE REFERENCES worker_tasks,
    part_count INTEGER     NOT NULL CHECK (part_count BETWEEN 1 AND 50),
    status     VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED', 'PARTIAL', 'FAILED'))
);

CREATE TABLE discovery_pages (
    snapshot_id   UUID         NOT NULL REFERENCES discovery_snapshots,
    part          INTEGER      NOT NULL,
    route         VARCHAR(500) NOT NULL,
    state_key     VARCHAR(60)  NOT NULL,
    status        VARCHAR(20)  NOT NULL CHECK (status IN ('SUCCEEDED', 'FAILED')),
    error_code    VARCHAR(80),
    element_count INTEGER      NOT NULL,
    PRIMARY KEY (snapshot_id, part)
);

CREATE TABLE discovered_elements (
    id              UUID PRIMARY KEY,
    snapshot_id     UUID         NOT NULL REFERENCES discovery_snapshots,
    element_key     VARCHAR(32)  NOT NULL,
    route           VARCHAR(500) NOT NULL,
    state_key       VARCHAR(60)  NOT NULL,
    role            VARCHAR(40),
    accessible_name VARCHAR(500),
    test_id         VARCHAR(200),
    visible_text    VARCHAR(200),
    locator         JSONB,
    match_count     INTEGER      NOT NULL CHECK (match_count >= 0),
    verification    VARCHAR(20)  NOT NULL CHECK (verification IN ('VERIFIED', 'AMBIGUOUS', 'UNVERIFIED')),
    CONSTRAINT uq_element UNIQUE (snapshot_id, element_key),
    CONSTRAINT verified_means_one CHECK (verification <> 'VERIFIED' OR (match_count = 1 AND locator IS NOT NULL))
);
CREATE INDEX idx_elements_route ON discovered_elements (snapshot_id, route);

-- Steps a person wrote and approved to reach a page state, such as signed in. The AI never writes these.
CREATE TABLE discovery_journeys (
    id             UUID PRIMARY KEY,
    environment_id UUID        NOT NULL REFERENCES environments,
    state_key      VARCHAR(40) NOT NULL,
    steps          JSONB       NOT NULL,
    status         VARCHAR(20) NOT NULL CHECK (status IN ('DRAFT', 'APPROVED')),
    created_by     UUID        NOT NULL REFERENCES users,
    approved_by    UUID REFERENCES users,
    approved_at    TIMESTAMPTZ,
    updated_at     TIMESTAMPTZ NOT NULL,
    version        BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT uq_journey_state UNIQUE (environment_id, state_key),
    CONSTRAINT approval_is_complete CHECK ((status = 'APPROVED') = (approved_by IS NOT NULL AND approved_at IS NOT NULL))
);
