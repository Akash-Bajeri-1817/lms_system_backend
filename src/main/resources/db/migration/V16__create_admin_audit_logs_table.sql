CREATE TABLE admin_audit_logs (
    id           BIGSERIAL PRIMARY KEY,
    actor_id     BIGINT NOT NULL REFERENCES users(id),
    actor_email  VARCHAR(255) NOT NULL,
    action       VARCHAR(100) NOT NULL,
    target_type  VARCHAR(50) NOT NULL,
    target_id    BIGINT,
    details      TEXT,
    created_at   TIMESTAMP NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_audit_created_at ON admin_audit_logs(created_at DESC);
CREATE INDEX idx_audit_action ON admin_audit_logs(action);
