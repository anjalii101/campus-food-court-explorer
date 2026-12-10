package com.campusfoodcourt.campus_foodcourt.vendors;

import com.campusfoodcourt.campus_foodcourt.entity.AccountStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Lock order of vendor onboarding (same as the rest of the application, extended): users &rarr; vendor_applications
 * &rarr; outlets. See {@code UserRepository} and {@link VendorApplicationService}.
 */
public interface VendorApplicationRepository extends JpaRepository<VendorApplication, UUID> {

    /** Name of the partial unique index allowing one PENDING application per user (V10). */
    String ONE_PENDING_INDEX = "uk_vendor_applications_one_pending_per_applicant";
    /** Name of the partial unique index allowing one APPROVED application per user (V10). */
    String ONE_APPROVED_INDEX = "uk_vendor_applications_one_approved_per_applicant";

    /**
     * The applicant of an application, without locking anything. The column is never updated, so reading it before
     * taking any lock is safe; it is needed first because the user row must be locked before the application row.
     */
    @Query("select a.applicantUserId from VendorApplication a where a.id = :id")
    Optional<Long> findApplicantUserIdById(@Param("id") UUID id);

    /** SELECT ... FOR UPDATE: serialises approvals and rejections of the same application. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from VendorApplication a where a.id = :id")
    Optional<VendorApplication> findByIdForUpdate(@Param("id") UUID id);

    boolean existsByApplicantUserIdAndStatus(Long applicantUserId, VendorApplicationStatus status);

    /** An applicant's history, newest first. */
    List<VendorApplication> findByApplicantUserIdOrderByCreatedAtDescIdDesc(Long applicantUserId);

    Optional<VendorApplication> findByIdAndApplicantUserId(UUID id, Long applicantUserId);

    /** Admin queue: oldest first, so applications are reviewed in the order they arrived. */
    @Query(value = "select a from VendorApplication a where a.status = :status order by a.createdAt asc, a.id asc",
            countQuery = "select count(a) from VendorApplication a where a.status = :status")
    Page<VendorApplication> findQueue(@Param("status") VendorApplicationStatus status, Pageable pageable);

    @Query(value = "select a from VendorApplication a order by a.createdAt asc, a.id asc",
            countQuery = "select count(a) from VendorApplication a")
    Page<VendorApplication> findQueue(Pageable pageable);

    /** Who applied: only the fields an administrator needs to review, never credentials. */
    interface ApplicantSummary {
        Long getId();

        String getName();

        String getEmail();

        AccountStatus getAccountStatus();
    }

    @Query("select u.id as id, u.name as name, u.email as email, u.accountStatus as accountStatus"
            + " from User u where u.id in :ids")
    List<ApplicantSummary> findApplicantSummaries(@Param("ids") Collection<Long> ids);
}
