package com.campusfoodcourt.campus_foodcourt.audit;

/** Audited administrative actions (database CHECK ck_admin_audit_events_action), each with its kind of target. */
public enum AdminAuditAction {
    VENDOR_APPLICATION_APPROVED(AdminAuditTargetType.VENDOR_APPLICATION),
    VENDOR_APPLICATION_REJECTED(AdminAuditTargetType.VENDOR_APPLICATION),
    OUTLET_SUSPENDED(AdminAuditTargetType.OUTLET),
    OUTLET_REINSTATED(AdminAuditTargetType.OUTLET);

    private final AdminAuditTargetType targetType;

    AdminAuditAction(AdminAuditTargetType targetType) {
        this.targetType = targetType;
    }

    public AdminAuditTargetType targetType() {
        return targetType;
    }
}
