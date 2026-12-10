package com.campusfoodcourt.campus_foodcourt.vendors;

import com.campusfoodcourt.campus_foodcourt.common.Preconditions;
import com.campusfoodcourt.campus_foodcourt.common.Timestamps;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A user's application to become a vendor (table vendor_applications, migration V10).
 * <p>
 * The {@code proposed*} fields are the outlet details exactly as submitted and never change afterwards: approval copies
 * them into a new outlet, and later edits of that outlet do not touch the application. Applications are never deleted,
 * so they form the applicant's history and, together with {@code reviewedByUserId} / {@code reviewedAt} /
 * {@code rejectionReason}, the record of every decision.
 * <p>
 * Users and outlets are referenced by plain ids, like {@code Outlet.vendorUserId}: this feature never loads the User
 * entity (or its password hash) through an association.
 */
@Entity
@Table(name = "vendor_applications")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class VendorApplication {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "applicant_user_id", nullable = false, updatable = false)
    private Long applicantUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private VendorApplicationStatus status;

    @Column(name = "proposed_name", nullable = false, updatable = false, length = 100)
    private String proposedName;

    @Column(name = "proposed_description", updatable = false, length = 1000)
    private String proposedDescription;

    @Column(name = "proposed_location", nullable = false, updatable = false, length = 200)
    private String proposedLocation;

    @Column(name = "proposed_contact_phone", updatable = false, length = 20)
    private String proposedContactPhone;

    @Column(name = "proposed_contact_email", updatable = false, length = 255)
    private String proposedContactEmail;

    /** The outlet created by the approval; null unless APPROVED. */
    @Column(name = "outlet_id")
    private UUID outletId;

    /** users.id of the administrator who decided; null while PENDING. */
    @Column(name = "reviewed_by_user_id")
    private Long reviewedByUserId;

    /** Decision time; null while PENDING. */
    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    /** Shown to the applicant; present exactly when REJECTED. */
    @Column(name = "rejection_reason", length = 1000)
    private String rejectionReason;

    /** Optimistic-lock version; clients send it back with approve/reject and get 409 if it is stale. */
    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** A new PENDING application. Optional details that are blank are stored as NULL. */
    public VendorApplication(long applicantUserId, String proposedName, String proposedDescription,
                             String proposedLocation, String proposedContactPhone, String proposedContactEmail,
                             Clock clock) {
        this.applicantUserId = applicantUserId;
        this.status = VendorApplicationStatus.PENDING;
        this.proposedName = Preconditions.requireNonBlank(proposedName, "proposedName");
        this.proposedDescription = Preconditions.blankToNull(proposedDescription);
        this.proposedLocation = Preconditions.requireNonBlank(proposedLocation, "proposedLocation");
        this.proposedContactPhone = Preconditions.blankToNull(proposedContactPhone);
        this.proposedContactEmail = Preconditions.blankToNull(proposedContactEmail);
        this.createdAt = Timestamps.now(clock);
        this.updatedAt = this.createdAt;
    }

    public boolean isPending() {
        return status == VendorApplicationStatus.PENDING;
    }

    /**
     * PENDING &rarr; APPROVED. Status, outlet, reviewer and decision time change together, so Hibernate writes them in
     * one UPDATE (which also increments the version), and ck_vendor_applications_approved_has_outlet holds after it.
     */
    void approve(UUID outletId, long reviewerUserId, Clock clock) {
        requirePending();
        this.status = VendorApplicationStatus.APPROVED;
        this.outletId = Objects.requireNonNull(outletId, "outletId");
        decide(reviewerUserId, clock);
    }

    /** PENDING &rarr; REJECTED with a non-blank reason that the applicant can read. */
    void reject(String reason, long reviewerUserId, Clock clock) {
        requirePending();
        this.status = VendorApplicationStatus.REJECTED;
        this.rejectionReason = Preconditions.requireNonBlank(reason, "reason");
        decide(reviewerUserId, clock);
    }

    private void decide(long reviewerUserId, Clock clock) {
        this.reviewedByUserId = reviewerUserId;
        this.reviewedAt = Timestamps.now(clock);
        this.updatedAt = this.reviewedAt;
    }

    private void requirePending() {
        if (!isPending()) {
            throw new IllegalStateException("Application " + id + " is already " + status);
        }
    }
}
