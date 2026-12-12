-- Esquema inicial. Los instantes se guardan como milisegundos epoch (orden numérico estable).
CREATE TABLE users (
    id TEXT PRIMARY KEY,
    username TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    role TEXT NOT NULL,
    perm_pre TEXT,
    perm_pro TEXT,
    active INTEGER NOT NULL DEFAULT 1,
    created_at INTEGER NOT NULL,
    last_login_at INTEGER
);

CREATE TABLE ci_tokens (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    prefix TEXT NOT NULL,
    token_hash TEXT NOT NULL UNIQUE,
    scopes TEXT NOT NULL,
    deployment_ids TEXT NOT NULL DEFAULT '',
    created_by TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    expires_at INTEGER,
    last_used_at INTEGER,
    revoked INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE operations (
    id TEXT PRIMARY KEY,
    scope TEXT NOT NULL,
    app_id TEXT NOT NULL,
    environment TEXT NOT NULL,
    action TEXT NOT NULL,
    release_id TEXT,
    status TEXT NOT NULL,
    requested_by TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    finished_at INTEGER,
    error_json TEXT,
    output TEXT,
    executor_operation_id TEXT,
    idempotency_key TEXT,
    request_hash TEXT
);
CREATE UNIQUE INDEX ux_operations_idempotency ON operations (idempotency_key, requested_by, app_id, environment)
    WHERE idempotency_key IS NOT NULL;
CREATE INDEX ix_operations_active ON operations (scope, app_id, environment, status);

CREATE TABLE releases (
    id TEXT PRIMARY KEY,
    deployment_id TEXT NOT NULL,
    image TEXT NOT NULL,
    previous_image TEXT,
    git_sha TEXT,
    ref TEXT,
    run_url TEXT,
    kind TEXT NOT NULL,
    status TEXT NOT NULL,
    requested_by TEXT NOT NULL,
    operation_id TEXT,
    created_at INTEGER NOT NULL,
    finished_at INTEGER
);
CREATE INDEX ix_releases_deployment ON releases (deployment_id, created_at DESC);

CREATE TABLE audit_log (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    id TEXT NOT NULL UNIQUE,
    occurred_at INTEGER NOT NULL,
    actor TEXT NOT NULL,
    actor_type TEXT NOT NULL,
    actor_role TEXT,
    source_ip TEXT,
    action TEXT NOT NULL,
    resource TEXT NOT NULL,
    result TEXT NOT NULL,
    request_id TEXT,
    details_json TEXT
);
CREATE INDEX ix_audit_time ON audit_log (occurred_at);

CREATE TRIGGER audit_log_no_update BEFORE UPDATE ON audit_log
BEGIN
    SELECT RAISE(ABORT, 'audit_log is append-only');
END;

CREATE TRIGGER audit_log_no_delete BEFORE DELETE ON audit_log
BEGIN
    SELECT RAISE(ABORT, 'audit_log is append-only');
END;

CREATE TABLE alerts (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    severity TEXT NOT NULL,
    status TEXT NOT NULL,
    summary TEXT,
    deployment_id TEXT,
    labels_json TEXT NOT NULL,
    starts_at INTEGER NOT NULL,
    ends_at INTEGER,
    updated_at INTEGER NOT NULL
);
CREATE INDEX ix_alerts_status ON alerts (status, starts_at DESC);

CREATE TABLE notification_channels (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL UNIQUE,
    type TEXT NOT NULL,
    enabled INTEGER NOT NULL DEFAULT 1,
    min_severity TEXT NOT NULL,
    config_json TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    last_test_at INTEGER,
    last_test_ok INTEGER
);

CREATE TABLE settings (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
);
