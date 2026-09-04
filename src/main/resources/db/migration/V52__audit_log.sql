-- #297: one row per business-critical mutation (POST/PUT/DELETE/PATCH on the
-- tenant-scoped /api/** write endpoints). Written by AuditLogInterceptor after a
-- 2xx/3xx response; a failed insert never breaks the request.

CREATE TABLE audit_log (
    id            BIGSERIAL PRIMARY KEY,
    business_id   BIGINT,
    actor_user_id BIGINT,
    method        VARCHAR(10)  NOT NULL,
    entity_type   VARCHAR(40),
    entity_id     VARCHAR(64),
    path          VARCHAR(255) NOT NULL,
    status        INTEGER      NOT NULL,
    summary       VARCHAR(255),
    created_at    TIMESTAMP    NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_audit_log_business_created ON audit_log (business_id, created_at DESC);
CREATE INDEX idx_audit_log_actor            ON audit_log (actor_user_id);
