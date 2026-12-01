ALTER TABLE users
    ALTER COLUMN password_hash DROP NOT NULL,
    ADD COLUMN sso_issuer VARCHAR(512),
    ADD COLUMN sso_subject VARCHAR(255),
    ADD COLUMN sso_version BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN sso_email_link_allowed BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT ck_users_sso_identity_pair CHECK ((sso_issuer IS NULL) = (sso_subject IS NULL));

CREATE UNIQUE INDEX uq_users_sso_identity ON users (sso_issuer, sso_subject) WHERE sso_issuer IS NOT NULL;

CREATE TABLE sso_seen_states (
    state_hash CHAR(64) PRIMARY KEY,
    expires_at BIGINT NOT NULL
);
CREATE INDEX idx_sso_seen_states_expires_at ON sso_seen_states(expires_at);

CREATE TABLE sso_handoffs (
    code_hash CHAR(64) PRIMARY KEY,
    user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    sso_version BIGINT NOT NULL,
    bind_hash BYTEA NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    id_token TEXT,
    expires_at BIGINT NOT NULL
);
CREATE INDEX idx_sso_handoffs_expires_at ON sso_handoffs(expires_at);
CREATE INDEX idx_sso_handoffs_user_id ON sso_handoffs(user_id);

CREATE TABLE sso_sessions (
    id VARCHAR(36) PRIMARY KEY,
    user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    sso_version BIGINT NOT NULL,
    provider_hash CHAR(64) NOT NULL,
    id_token TEXT,
    expires_at BIGINT NOT NULL
);
CREATE INDEX idx_sso_sessions_expires_at ON sso_sessions(expires_at);
CREATE INDEX idx_sso_sessions_user_id ON sso_sessions(user_id);
