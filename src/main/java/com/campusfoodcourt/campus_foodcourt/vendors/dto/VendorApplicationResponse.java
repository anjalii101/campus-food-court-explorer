package com.campusfoodcourt.campus_foodcourt.vendors.dto;

import com.campusfoodcourt.campus_foodcourt.vendors.VendorApplication;
import com.campusfoodcourt.campus_foodcourt.vendors.VendorApplicationStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * An application as its applicant sees it: what they submitted and the outcome. It contains no data about other
 * users: not the reviewing administrator's id, nor internal fields such as the version.
 *
 * @param decidedAt       when an administrator approved or rejected it; null while PENDING
 * @param rejectionReason present only when REJECTED
 * @param outletId        the outlet created by the approval; present only when APPROVED
 */
public record VendorApplicationResponse(
        UUID id,
        VendorApplicationStatus status,
        String proposedName,
        String proposedDescription,
        String proposedLocation,
        String proposedContactPhone,
        String proposedContactEmail,
        Instant submittedAt,
        Instant decidedAt,
        String rejectionReason,
        UUID outletId) {

    public static VendorApplicationResponse from(VendorApplication a) {
        return new VendorApplicationResponse(a.getId(), a.getStatus(), a.getProposedName(),
                a.getProposedDescription(), a.getProposedLocation(), a.getProposedContactPhone(),
                a.getProposedContactEmail(), a.getCreatedAt(), a.getReviewedAt(), a.getRejectionReason(),
                a.getOutletId());
    }
}
