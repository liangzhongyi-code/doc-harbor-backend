CREATE TABLE IF NOT EXISTS leave_notification_outbox (
    id UUID PRIMARY KEY,
    leave_id UUID REFERENCES harbor_records(id),
    event_type VARCHAR(40) NOT NULL,
    logical_key TEXT NOT NULL UNIQUE,
    payload JSONB NOT NULL,
    source_instance_id UUID,
    status VARCHAR(32) NOT NULL DEFAULT 'pending',
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_id UUID,
    lease_until TIMESTAMPTZ,
    accepted_at TIMESTAMPTZ,
    last_error TEXT,
    daily_date DATE,
    part INTEGER,
    expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE UNIQUE INDEX IF NOT EXISTS leave_daily_part ON leave_notification_outbox(daily_date, part) WHERE daily_date IS NOT NULL;
CREATE INDEX IF NOT EXISTS leave_notifications_due ON leave_notification_outbox(status, next_attempt_at);
CREATE INDEX IF NOT EXISTS leave_notifications_order ON leave_notification_outbox(leave_id, created_at, id);
CREATE TABLE IF NOT EXISTS leave_daily_runs (
    day DATE PRIMARY KEY,
    entry_count INTEGER NOT NULL CHECK (entry_count >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE UNIQUE INDEX IF NOT EXISTS managed_leave_delegation ON harbor_records((data->>'leaveId'))
    WHERE kind='delegation' AND data->>'source'='leave' AND state<>'purged';
