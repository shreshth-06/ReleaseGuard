-- Phase 1 migration foundation: reliable messaging only. Business tables arrive with their features.

CREATE TABLE outbox_events (
    id             UUID PRIMARY KEY,
    aggregate_type VARCHAR(60)  NOT NULL,
    aggregate_id   UUID         NOT NULL,
    topic          VARCHAR(160) NOT NULL,
    message_key    VARCHAR(200) NOT NULL,
    payload        JSONB        NOT NULL,
    correlation_id UUID         NOT NULL,
    retry_count    INTEGER      NOT NULL DEFAULT 0 CHECK (retry_count >= 0),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at   TIMESTAMPTZ,
    CONSTRAINT outbox_topic_convention CHECK (topic ~ '^rg\.(execution|failure|worker)\.[a-z-]+\.[a-z-]+\.v[1-9][0-9]*$')
);
CREATE INDEX idx_outbox_unpublished ON outbox_events (created_at) WHERE published_at IS NULL;

CREATE TABLE processed_events (
    consumer_name VARCHAR(120) NOT NULL,
    event_id      UUID         NOT NULL,
    result_ref    VARCHAR(200),
    processed_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer_name, event_id)
);
