package com.campusfoodcourt.campus_foodcourt.audit;

/** What an audit event's {@code target_id} refers to (database CHECK ck_admin_audit_events_target_type). */
public enum AdminAuditTargetType {
    /** vendor_applications.id */
    VENDOR_APPLICATION,
    /** outlets.id */
    OUTLET
}
