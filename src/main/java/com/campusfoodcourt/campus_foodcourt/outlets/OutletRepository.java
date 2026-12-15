package com.campusfoodcourt.campus_foodcourt.outlets;

import com.campusfoodcourt.campus_foodcourt.entity.AccountStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface OutletRepository extends JpaRepository<Outlet, UUID> {

    /** Name of the case-insensitive unique index on outlets.name (V4). */
    String NAME_UNIQUE_INDEX = "uk_outlets_name_lower";
    /** Name of the unique constraint allowing one outlet per vendor (V4). */
    String VENDOR_UNIQUE_CONSTRAINT = "uk_outlets_vendor_user_id";

    Optional<Outlet> findByVendorUserId(Long vendorUserId);

    /**
     * The vendor's outlet, row-locked for the rest of the transaction ({@code PESSIMISTIC_WRITE}, which Hibernate renders
     * as {@code FOR NO KEY UPDATE} on PostgreSQL). Two callers of this method exclude each other, which serialises
     * changes that must see a stable per-outlet count, such as the category limit. It does not block inserting dishes
     * or categories (their foreign-key check only needs {@code FOR KEY SHARE} on the outlet), but it does wait for, and
     * block, an {@code UPDATE} of the outlet row (M3 profile edits, suspension).
     * <p>
     * Locking: vendor onboarding takes users &rarr; vendor_applications &rarr; outlets. Within the menu, only category
     * creation takes this outlet lock, and it takes no other menu row lock before it. Other menu operations lock a
     * category before any dish; see {@code MenuCategoryRepository#findByIdAndOutletIdForUpdate} and
     * docs/menu-management.md.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Outlet o where o.vendorUserId = :vendorUserId")
    Optional<Outlet> findByVendorUserIdForUpdate(@Param("vendorUserId") Long vendorUserId);

    /**
     * Visibility rule of public discovery: the outlet is ACTIVE <b>and</b> its owner's account is ACTIVE. Account status
     * and outlet status stay independent; a suspended or deactivated vendor's outlet is simply not listed. The
     * subquery only tests the owner's status, it never loads the User entity.
     */
    String PUBLICLY_VISIBLE = " o.status = :outletActive and exists (select 1 from User u"
            + " where u.id = o.vendorUserId and u.accountStatus = :accountActive)";

    @Query(value = "select o from Outlet o where" + PUBLICLY_VISIBLE + " order by lower(o.name) asc, o.id asc",
            countQuery = "select count(o) from Outlet o where" + PUBLICLY_VISIBLE)
    Page<Outlet> findPubliclyVisible(@Param("outletActive") OutletStatus outletActive,
                                     @Param("accountActive") AccountStatus accountActive, Pageable pageable);

    @Query("select o from Outlet o where o.id = :id and" + PUBLICLY_VISIBLE)
    Optional<Outlet> findPubliclyVisibleById(@Param("id") UUID id, @Param("outletActive") OutletStatus outletActive,
                                             @Param("accountActive") AccountStatus accountActive);

    default Page<Outlet> findPubliclyVisible(Pageable pageable) {
        return findPubliclyVisible(OutletStatus.ACTIVE, AccountStatus.ACTIVE, pageable);
    }

    default Optional<Outlet> findPubliclyVisibleById(UUID id) {
        return findPubliclyVisibleById(id, OutletStatus.ACTIVE, AccountStatus.ACTIVE);
    }

    /** Administrative listing, by name. */
    @Query(value = "select o from Outlet o order by lower(o.name) asc, o.id asc",
            countQuery = "select count(o) from Outlet o")
    Page<Outlet> findAllByName(Pageable pageable);

    @Query(value = "select o from Outlet o where o.status = :status order by lower(o.name) asc, o.id asc",
            countQuery = "select count(o) from Outlet o where o.status = :status")
    Page<Outlet> findAllByName(@Param("status") OutletStatus status, Pageable pageable);
}
