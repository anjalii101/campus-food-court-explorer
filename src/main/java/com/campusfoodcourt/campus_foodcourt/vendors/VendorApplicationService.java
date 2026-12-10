package com.campusfoodcourt.campus_foodcourt.vendors;

import com.campusfoodcourt.campus_foodcourt.audit.AdminAuditAction;
import com.campusfoodcourt.campus_foodcourt.audit.AdminAuditService;
import com.campusfoodcourt.campus_foodcourt.common.DatabaseConstraints;
import com.campusfoodcourt.campus_foodcourt.common.PageResponse;
import com.campusfoodcourt.campus_foodcourt.entity.AccountStatus;
import com.campusfoodcourt.campus_foodcourt.exception.ConflictException;
import com.campusfoodcourt.campus_foodcourt.exception.ConflictException.Reason;
import com.campusfoodcourt.campus_foodcourt.exception.OperationNotPermittedException;
import com.campusfoodcourt.campus_foodcourt.exception.ResourceNotFoundException;
import com.campusfoodcourt.campus_foodcourt.outlets.OutletService;
import com.campusfoodcourt.campus_foodcourt.repository.UserRepository;
import com.campusfoodcourt.campus_foodcourt.security.Roles;
import com.campusfoodcourt.campus_foodcourt.vendors.VendorApplicationRepository.ApplicantSummary;
import com.campusfoodcourt.campus_foodcourt.vendors.dto.AdminVendorApplicationResponse;
import com.campusfoodcourt.campus_foodcourt.vendors.dto.VendorApplicationRequest;
import com.campusfoodcourt.campus_foodcourt.vendors.dto.VendorApplicationResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Vendor onboarding: users apply, administrators approve or reject.
 *
 * <h2>Locking</h2>
 * Lock order is always users &rarr; vendor_applications &rarr; outlets, the same "user row first" order used by
 * login, refresh and account-status changes, so these operations cannot deadlock with each other:
 * <ul>
 *   <li><b>Submit</b> share-locks the applicant ({@code FOR SHARE}). It cannot interleave with an approval of the same
 *       user (which holds {@code FOR UPDATE} while changing the role) or with a status change.</li>
 *   <li><b>Approve</b> locks the applicant {@code FOR UPDATE}, then the application {@code FOR UPDATE}, then inserts the
 *       outlet.</li>
 *   <li><b>Reject</b> locks only the application {@code FOR UPDATE}; it changes nothing else.</li>
 * </ul>
 * Every check that matters is also enforced by the database (partial unique indexes, CHECK constraints, unique outlet
 * name/owner), so a race that slips past a service check still fails safely and is reported as 409.
 */
@Service
public class VendorApplicationService {

    private static final Logger log = LoggerFactory.getLogger(VendorApplicationService.class);

    private static final Set<String> DUPLICATE_APPLICATION_INDEXES = Set.of(
            VendorApplicationRepository.ONE_PENDING_INDEX, VendorApplicationRepository.ONE_APPROVED_INDEX);

    private final VendorApplicationRepository applications;
    private final UserRepository users;
    private final OutletService outletService;
    private final AdminAuditService audit;
    private final Clock clock;

    public VendorApplicationService(VendorApplicationRepository applications, UserRepository users,
                                    OutletService outletService, AdminAuditService audit, Clock clock) {
        this.applications = applications;
        this.users = users;
        this.outletService = outletService;
        this.audit = audit;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ applicant

    /**
     * Creates a PENDING application. The applicant's role is <b>not</b> changed.
     * <p>
     * {@code hasRole('USER')} lets vendors through (they inherit ROLE_USER), so eligibility is decided by the
     * <b>stored</b> role, read from the database under the applicant's share lock: it must be exactly ROLE_USER.
     * Vendors and administrators get 403.
     */
    @PreAuthorize("hasRole('USER')")
    @Transactional
    public VendorApplicationResponse submit(long applicantUserId, VendorApplicationRequest request) {
        // 1. Share-lock the applicant: a concurrent approval (role change) or status change completes entirely before
        //    or after this transaction, so the checks below see a stable account.
        users.findByIdForShare(applicantUserId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (users.findAccountStatusById(applicantUserId).orElse(null) != AccountStatus.ACTIVE) {
            throw new OperationNotPermittedException("Only active accounts can apply to become a vendor");
        }
        if (!Roles.USER.equals(users.findRoleById(applicantUserId).orElse(null))) {
            throw new OperationNotPermittedException("Only student accounts can apply to become a vendor");
        }
        // 2. Friendly checks. The partial unique indexes enforce the same rules for concurrent submissions.
        if (applications.existsByApplicantUserIdAndStatus(applicantUserId, VendorApplicationStatus.PENDING)) {
            throw new ConflictException(Reason.DUPLICATE_APPLICATION, "You already have a pending vendor application");
        }
        if (applications.existsByApplicantUserIdAndStatus(applicantUserId, VendorApplicationStatus.APPROVED)) {
            throw new ConflictException(Reason.DUPLICATE_APPLICATION, "Your vendor application was already approved");
        }
        VendorApplication application = new VendorApplication(applicantUserId, trim(request.proposedName()),
                trim(request.proposedDescription()), trim(request.proposedLocation()),
                trim(request.proposedContactPhone()), trim(request.proposedContactEmail()), clock);
        try {
            applications.saveAndFlush(application);
        } catch (DataIntegrityViolationException e) {
            if (DatabaseConstraints.isViolationOf(e, DUPLICATE_APPLICATION_INDEXES)) {
                // A concurrent submission of the same user committed first.
                throw new ConflictException(Reason.DUPLICATE_APPLICATION,
                        "You already have a pending vendor application");
            }
            throw e;
        }
        log.info("Vendor application {} submitted by user id {}", application.getId(), applicantUserId);
        return VendorApplicationResponse.from(application);
    }

    /** The caller's own applications, newest first. Vendors can read theirs too (they inherit ROLE_USER). */
    @PreAuthorize("hasRole('USER')")
    @Transactional(readOnly = true)
    public List<VendorApplicationResponse> history(long applicantUserId) {
        return applications.findByApplicantUserIdOrderByCreatedAtDescIdDesc(applicantUserId).stream()
                .map(VendorApplicationResponse::from)
                .toList();
    }

    /** One of the caller's own applications. Someone else's application is reported as not found (404), not 403. */
    @PreAuthorize("hasRole('USER')")
    @Transactional(readOnly = true)
    public VendorApplicationResponse ownApplication(long applicantUserId, UUID applicationId) {
        return applications.findByIdAndApplicantUserId(applicationId, applicantUserId)
                .map(VendorApplicationResponse::from)
                .orElseThrow(VendorApplicationService::notFound);
    }

    // ------------------------------------------------------------------ administrator

    /** The review queue, oldest first, optionally filtered by status. */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public PageResponse<AdminVendorApplicationResponse> list(VendorApplicationStatus status, int page, int size) {
        PageRequest pageRequest = PageRequest.of(page, size);
        Page<VendorApplication> found = status == null ? applications.findQueue(pageRequest)
                : applications.findQueue(status, pageRequest);
        Map<Long, ApplicantSummary> applicants = applicants(found.getContent());
        return PageResponse.of(found,
                a -> AdminVendorApplicationResponse.from(a, applicants.get(a.getApplicantUserId())));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public AdminVendorApplicationResponse get(UUID applicationId) {
        return adminView(applications.findById(applicationId).orElseThrow(VendorApplicationService::notFound));
    }

    /**
     * Approves a PENDING application: creates the outlet from the proposed details and promotes the applicant from
     * ROLE_USER to ROLE_VENDOR, all in this one transaction. Any failure rolls everything back, leaving the
     * application PENDING, no outlet, and the role unchanged.
     * <ol>
     *   <li>Read the applicant id (never updated, so no lock is needed yet).</li>
     *   <li>Lock the applicant's user row {@code FOR UPDATE} (user row first, as everywhere). This waits for, and then
     *       holds off, logins/refreshes (share lock), a submission (share lock) and a status change of that user.</li>
     *   <li>The account must be ACTIVE: a SUSPENDED or DEACTIVATED applicant cannot be approved (409); the application
     *       stays PENDING and can still be rejected.</li>
     *   <li>The stored role must still be exactly ROLE_USER (409 otherwise).</li>
     *   <li>Lock the application row {@code FOR UPDATE}; a concurrent approve/reject of it waits here.</li>
     *   <li>It must be PENDING (409) and</li>
     *   <li>its version must equal the one the administrator reviewed (409 STALE_VERSION).</li>
     *   <li>Create the outlet from the proposed details and</li>
     *   <li>flush the INSERT. A name already used by another outlet (unique ignoring case, also by an outlet being
     *       created concurrently) or an existing outlet of this user is reported as 409.</li>
     *   <li>Set status APPROVED, outlet id, reviewer and decision time; Hibernate writes these in one UPDATE that also
     *       increments the version ({@code ... where id = ? and version = ?}). The outlet already exists, so the
     *       foreign key and ck_vendor_applications_approved_has_outlet hold after this statement.</li>
     *   <li>Change the role with a compare-and-set {@code UPDATE users ... where role = 'ROLE_USER'}; it must affect
     *       exactly one row.</li>
     *   <li>Record the audit event; everything commits together.</li>
     * </ol>
     * Roles are loaded from the database on every request, so the new vendor's existing access tokens carry the
     * vendor role from their next request on; no token has to be reissued.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public AdminVendorApplicationResponse approve(long adminUserId, UUID applicationId, long expectedVersion) {
        // 1.
        Long applicantId = applications.findApplicantUserIdById(applicationId)
                .orElseThrow(VendorApplicationService::notFound);
        // 2.
        users.findByIdForUpdate(applicantId).orElseThrow(VendorApplicationService::notFound);
        // 3. Read from the database under the lock, never from entity state.
        if (users.findAccountStatusById(applicantId).orElse(null) != AccountStatus.ACTIVE) {
            throw new ConflictException(Reason.APPLICANT_NOT_ACTIVE,
                    "The applicant's account is not active, so the application cannot be approved");
        }
        // 4.
        if (!Roles.USER.equals(users.findRoleById(applicantId).orElse(null))) {
            throw new ConflictException(Reason.APPLICANT_NOT_ELIGIBLE,
                    "The applicant's account is no longer eligible to become a vendor");
        }
        // 5.
        VendorApplication application = applications.findByIdForUpdate(applicationId)
                .orElseThrow(VendorApplicationService::notFound);
        // 6. + 7.
        requirePendingWithVersion(application, expectedVersion);
        // 8. + 9. (flushed inside; constraint violations become 409)
        UUID outletId = outletService.createForApprovedApplication(applicantId, application.getProposedName(),
                application.getProposedDescription(), application.getProposedLocation(),
                application.getProposedContactPhone(), application.getProposedContactEmail());
        // 10.
        application.approve(outletId, adminUserId, clock);
        applications.flush();
        // 11. The repository method flushes first and clears the persistence context afterwards.
        if (users.updateRoleIfCurrent(applicantId, Roles.USER, Roles.VENDOR) != 1) {
            throw new ConflictException(Reason.APPLICANT_NOT_ELIGIBLE,
                    "The applicant's account is no longer eligible to become a vendor");
        }
        // 12.
        audit.record(adminUserId, AdminAuditAction.VENDOR_APPLICATION_APPROVED, applicationId);
        log.info("Vendor application {} approved by user id {}: user id {} is now a vendor of outlet {}",
                applicationId, adminUserId, applicantId, outletId);
        return adminView(application);
    }

    /**
     * Rejects a PENDING application with a reason the applicant can read. Locks only the application row: the user's
     * role and account are not touched, so a SUSPENDED applicant's application can be rejected too. The applicant may
     * submit a new application immediately afterwards.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public AdminVendorApplicationResponse reject(long adminUserId, UUID applicationId, long expectedVersion,
                                                 String reason) {
        VendorApplication application = applications.findByIdForUpdate(applicationId)
                .orElseThrow(VendorApplicationService::notFound);
        requirePendingWithVersion(application, expectedVersion);
        application.reject(Objects.requireNonNull(reason, "reason").strip(), adminUserId, clock);
        applications.flush();
        audit.record(adminUserId, AdminAuditAction.VENDOR_APPLICATION_REJECTED, applicationId);
        log.info("Vendor application {} rejected by user id {}", applicationId, adminUserId);
        return adminView(application);
    }

    // ------------------------------------------------------------------ helpers

    private static void requirePendingWithVersion(VendorApplication application, long expectedVersion) {
        if (!application.isPending()) {
            throw new ConflictException(Reason.INVALID_STATE,
                    "The application has already been " + application.getStatus().name().toLowerCase(Locale.ROOT));
        }
        // The row is locked, so its version cannot change between this check and the UPDATE.
        if (application.getVersion() != expectedVersion) {
            throw ConflictException.staleVersion();
        }
    }

    private AdminVendorApplicationResponse adminView(VendorApplication application) {
        return AdminVendorApplicationResponse.from(application,
                applicants(List.of(application)).get(application.getApplicantUserId()));
    }

    private Map<Long, ApplicantSummary> applicants(List<VendorApplication> list) {
        Set<Long> ids = list.stream().map(VendorApplication::getApplicantUserId).collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return applications.findApplicantSummaries(ids).stream()
                .collect(Collectors.toMap(ApplicantSummary::getId, Function.identity()));
    }

    private static String trim(String value) {
        return value == null ? null : value.strip();
    }

    private static ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Vendor application not found");
    }
}
