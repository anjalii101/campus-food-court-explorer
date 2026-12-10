package com.campusfoodcourt.campus_foodcourt.vendors.dto;

import com.campusfoodcourt.campus_foodcourt.entity.AccountStatus;
import com.campusfoodcourt.campus_foodcourt.vendors.VendorApplication;
import com.campusfoodcourt.campus_foodcourt.vendors.VendorApplicationRepository.ApplicantSummary;
import com.campusfoodcourt.campus_foodcourt.vendors.VendorApplicationStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * An application as an administrator reviews it. Includes who applied (name, email, current account status, which
 * decides whether approval is possible) and the {@code version} to send back with approve/reject. Never includes
 * credentials or other account internals.
 */
public record AdminVendorApplicationResponse(
        UUID id,
        VendorApplicationStatus status,
        Applicant applicant,
        String proposedName,
        String proposedDescription,
        String proposedLocation,
        String proposedContactPhone,
        String proposedContactEmail,
        Instant submittedAt,
        Long reviewedByUserId,
        Instant decidedAt,
        String rejectionReason,
        UUID outletId,
        long version) {

    /** The applicant's account; {@code accountStatus} must be ACTIVE for an approval to succeed. */
    public record Applicant(Long userId, String name, String email, AccountStatus accountStatus) {

        static Applicant from(Long userId, ApplicantSummary summary) {
            return summary == null ? new Applicant(userId, null, null, null)
                    : new Applicant(summary.getId(), summary.getName(), summary.getEmail(), summary.getAccountStatus());
        }
    }

    public static AdminVendorApplicationResponse from(VendorApplication a, ApplicantSummary applicant) {
        return new AdminVendorApplicationResponse(a.getId(), a.getStatus(),
                Applicant.from(a.getApplicantUserId(), applicant), a.getProposedName(), a.getProposedDescription(),
                a.getProposedLocation(), a.getProposedContactPhone(), a.getProposedContactEmail(), a.getCreatedAt(),
                a.getReviewedByUserId(), a.getReviewedAt(), a.getRejectionReason(), a.getOutletId(), a.getVersion());
    }
}
