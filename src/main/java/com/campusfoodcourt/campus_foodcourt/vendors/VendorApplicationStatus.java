package com.campusfoodcourt.campus_foodcourt.vendors;

/**
 * Lifecycle of a vendor application (database CHECK ck_vendor_applications_status). {@code PENDING} is the only
 * non-final state; there is no withdrawal.
 */
public enum VendorApplicationStatus {
    /** Submitted, waiting for an administrator's decision. */
    PENDING,
    /** Approved: an outlet was created from the proposed details and the applicant became ROLE_VENDOR. */
    APPROVED,
    /** Rejected with a reason. The applicant stays ROLE_USER and may apply again. */
    REJECTED
}
