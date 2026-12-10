-- Vendor applications (maps entity com.campusfoodcourt.campus_foodcourt.vendors.VendorApplication) and the
-- administrative audit trail (maps com.campusfoodcourt.campus_foodcourt.audit.AdminAuditEvent).
--
-- Lifecycle: PENDING -> APPROVED | REJECTED. Rows are never deleted, so every user's application history is kept.
-- The proposed_* columns are the details exactly as submitted. Approval COPIES them into a new outlet; later outlet
-- edits never rewrite the application.
--
-- Approval writes, in one transaction and in this order (VendorApplicationService):
--   1. INSERT the outlet,
--   2. one UPDATE setting status = 'APPROVED' together with outlet_id, reviewer, reviewed_at and version,
--   3. UPDATE users.role ROLE_USER -> ROLE_VENDOR.
-- Because step 2 sets status and outlet_id in the same statement, the row satisfies
-- ck_vendor_applications_approved_has_outlet after every statement; no constraint has to be deferred.
CREATE TABLE vendor_applications (
    id                     UUID          PRIMARY KEY,
    applicant_user_id      BIGINT        NOT NULL,
    status                 VARCHAR(20)   NOT NULL,
    proposed_name          VARCHAR(100)  NOT NULL,
    proposed_description   VARCHAR(1000),
    proposed_location      VARCHAR(200)  NOT NULL,
    proposed_contact_phone VARCHAR(20),
    proposed_contact_email VARCHAR(255),
    outlet_id              UUID,
    reviewed_by_user_id    BIGINT,
    reviewed_at            TIMESTAMPTZ,
    rejection_reason       VARCHAR(1000),
    version                BIGINT        NOT NULL DEFAULT 0,
    created_at             TIMESTAMPTZ   NOT NULL,
    updated_at             TIMESTAMPTZ   NOT NULL,
    -- RESTRICT everywhere: history must never disappear because a user or outlet row is deleted.
    CONSTRAINT fk_vendor_applications_applicant FOREIGN KEY (applicant_user_id) REFERENCES users (id) ON DELETE RESTRICT,
    CONSTRAINT fk_vendor_applications_reviewer FOREIGN KEY (reviewed_by_user_id) REFERENCES users (id) ON DELETE RESTRICT,
    CONSTRAINT fk_vendor_applications_outlet FOREIGN KEY (outlet_id) REFERENCES outlets (id) ON DELETE RESTRICT,
    -- An outlet is created by exactly one approval.
    CONSTRAINT uk_vendor_applications_outlet_id UNIQUE (outlet_id),
    CONSTRAINT ck_vendor_applications_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    -- APPROVED if and only if an outlet was created.
    CONSTRAINT ck_vendor_applications_approved_has_outlet CHECK ((status = 'APPROVED') = (outlet_id IS NOT NULL)),
    -- PENDING if and only if no decision has been recorded yet; a decided application always has a decision time.
    CONSTRAINT ck_vendor_applications_pending_undecided CHECK ((status = 'PENDING') = (reviewed_at IS NULL)),
    -- Decision time and reviewer are recorded together or not at all.
    CONSTRAINT ck_vendor_applications_review_consistent CHECK ((reviewed_at IS NULL) = (reviewed_by_user_id IS NULL)),
    -- REJECTED if and only if a rejection reason is present, and that reason contains visible text.
    CONSTRAINT ck_vendor_applications_rejection_reason CHECK ((status = 'REJECTED') = (rejection_reason IS NOT NULL)),
    CONSTRAINT ck_vendor_applications_rejection_reason_not_blank
        CHECK (rejection_reason IS NULL OR rejection_reason ~ '[^[:space:]]'),
    CONSTRAINT ck_vendor_applications_proposed_name_not_blank CHECK (proposed_name ~ '[^[:space:]]'),
    CONSTRAINT ck_vendor_applications_proposed_location_not_blank CHECK (proposed_location ~ '[^[:space:]]'),
    CONSTRAINT ck_vendor_applications_version_non_negative CHECK (version >= 0),
    CONSTRAINT ck_vendor_applications_updated_after_created CHECK (updated_at >= created_at)
);

-- At most one PENDING and at most one APPROVED application per user. These hold even when two submissions (or two
-- approvals) race: the second statement fails here regardless of what the service checked beforehand.
-- Any number of REJECTED applications may exist (a rejected applicant may reapply).
CREATE UNIQUE INDEX uk_vendor_applications_one_pending_per_applicant
    ON vendor_applications (applicant_user_id) WHERE status = 'PENDING';
CREATE UNIQUE INDEX uk_vendor_applications_one_approved_per_applicant
    ON vendor_applications (applicant_user_id) WHERE status = 'APPROVED';

-- Admin review queue: "PENDING, oldest first".
CREATE INDEX idx_vendor_applications_status_created_at ON vendor_applications (status, created_at);
-- An applicant's own history, newest first.
CREATE INDEX idx_vendor_applications_applicant_created_at ON vendor_applications (applicant_user_id, created_at DESC);
-- Supports the RESTRICT check when a users row is deleted.
CREATE INDEX idx_vendor_applications_reviewed_by ON vendor_applications (reviewed_by_user_id);


-- Append-only audit trail of privileged (ROLE_ADMIN) actions. Each event is written in the same transaction as the
-- action itself, so an action is never committed without its event, and an event is never committed for an action
-- that was rolled back. Rows can only be inserted: UPDATE, DELETE and TRUNCATE are rejected by the triggers below.
--   target_id : vendor_applications.id or outlets.id, according to target_type (no FK: the target is polymorphic)
CREATE TABLE admin_audit_events (
    id            UUID         PRIMARY KEY,
    actor_user_id BIGINT       NOT NULL,
    action        VARCHAR(40)  NOT NULL,
    target_type   VARCHAR(30)  NOT NULL,
    target_id     UUID         NOT NULL,
    occurred_at   TIMESTAMPTZ  NOT NULL,
    CONSTRAINT fk_admin_audit_events_actor FOREIGN KEY (actor_user_id) REFERENCES users (id) ON DELETE RESTRICT,
    CONSTRAINT ck_admin_audit_events_action CHECK (action IN (
        'VENDOR_APPLICATION_APPROVED', 'VENDOR_APPLICATION_REJECTED', 'OUTLET_SUSPENDED', 'OUTLET_REINSTATED')),
    CONSTRAINT ck_admin_audit_events_target_type CHECK (target_type IN ('VENDOR_APPLICATION', 'OUTLET')),
    -- Each action has exactly one kind of target.
    CONSTRAINT ck_admin_audit_events_action_matches_target CHECK (
        (target_type = 'VENDOR_APPLICATION') = (action IN ('VENDOR_APPLICATION_APPROVED', 'VENDOR_APPLICATION_REJECTED')))
);

CREATE INDEX idx_admin_audit_events_target ON admin_audit_events (target_type, target_id, occurred_at);
CREATE INDEX idx_admin_audit_events_actor ON admin_audit_events (actor_user_id, occurred_at);

-- Append-only enforcement in the database itself, independent of application code:
--   * every UPDATE and every DELETE statement on admin_audit_events is rejected, even one that matches no rows
--     (statement-level triggers fire once per statement, before any row is touched);
--   * TRUNCATE is rejected (row-level triggers would not fire for TRUNCATE, so it needs its own trigger);
--   * INSERT has no trigger and is unaffected.
-- The rejected statement fails with SQLSTATE P0001 (raise_exception) and rolls back with its transaction.
-- Limits: this protects against ordinary DML by any role. It does not stop the table owner or a superuser from
-- deliberately disabling or dropping the triggers (ALTER TABLE ... DISABLE TRIGGER, DROP TRIGGER), nor a superuser
-- session with session_replication_role = replica, which skips triggers.
CREATE FUNCTION admin_audit_events_reject_modification() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'admin_audit_events is append-only: % is not allowed', TG_OP
        USING HINT = 'Audit events can only be inserted. Record a new event instead of changing or removing one.';
END;
$$;

CREATE TRIGGER trg_admin_audit_events_reject_update_delete
    BEFORE UPDATE OR DELETE ON admin_audit_events
    FOR EACH STATEMENT EXECUTE FUNCTION admin_audit_events_reject_modification();

CREATE TRIGGER trg_admin_audit_events_reject_truncate
    BEFORE TRUNCATE ON admin_audit_events
    FOR EACH STATEMENT EXECUTE FUNCTION admin_audit_events_reject_modification();
