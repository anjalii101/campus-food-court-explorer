package com.campusfoodcourt.campus_foodcourt.outlets;

import com.campusfoodcourt.campus_foodcourt.audit.AdminAuditAction;
import com.campusfoodcourt.campus_foodcourt.audit.AdminAuditService;
import com.campusfoodcourt.campus_foodcourt.common.DatabaseConstraints;
import com.campusfoodcourt.campus_foodcourt.common.PageResponse;
import com.campusfoodcourt.campus_foodcourt.exception.ConflictException;
import com.campusfoodcourt.campus_foodcourt.exception.ConflictException.Reason;
import com.campusfoodcourt.campus_foodcourt.exception.ResourceNotFoundException;
import com.campusfoodcourt.campus_foodcourt.outlets.dto.AdminOutletResponse;
import com.campusfoodcourt.campus_foodcourt.outlets.dto.OperatingHoursView;
import com.campusfoodcourt.campus_foodcourt.outlets.dto.UpdateOperatingHoursRequest;
import com.campusfoodcourt.campus_foodcourt.outlets.dto.UpdateOutletDetailsRequest;
import com.campusfoodcourt.campus_foodcourt.outlets.dto.VendorOutletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DayOfWeek;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/**
 * Outlet management by its vendor and by administrators.
 *
 * <h2>Ownership</h2>
 * A vendor's outlet is always resolved from the authenticated principal's user id ({@code vendor_user_id}); no vendor
 * operation accepts an outlet id or owner id from the client, so one vendor can never address another vendor's outlet.
 *
 * <h2>Concurrency</h2>
 * Every change carries the version the client last saw. A different current version is answered with 409 before
 * anything is written; a concurrent change that commits between that check and this transaction's UPDATE is caught by
 * JPA's {@code @Version} check ({@code ... where id = ? and version = ?}) and is answered with the same 409. Changes are
 * flushed inside the method, so such failures surface here and not at commit.
 *
 * <h2>Separate concepts</h2>
 * The administrative {@code status} (ACTIVE/SUSPENDED) is changed only by administrators; the vendor's
 * {@code manuallyClosed} flag only by the vendor. Neither operation touches the other.
 */
@Service
public class OutletService {

    private static final Logger log = LoggerFactory.getLogger(OutletService.class);

    private final OutletRepository outlets;
    private final AdminAuditService audit;
    private final Clock clock;

    public OutletService(OutletRepository outlets, AdminAuditService audit, Clock clock) {
        this.outlets = outlets;
        this.audit = audit;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ vendor approval

    /**
     * Creates the outlet of a newly approved vendor from the application's proposed details and flushes the INSERT,
     * so constraint violations surface here. Only callable inside the approval's transaction
     * ({@link Propagation#MANDATORY}); there is no other way to create an outlet.
     *
     * @return the new outlet's id
     * @throws ConflictException OUTLET_NAME_TAKEN if another outlet already uses the name (ignoring case), including
     *                           one inserted by a concurrent, not yet committed approval (PostgreSQL then waits for that
     *                           transaction and fails only if it commits); VENDOR_ALREADY_HAS_OUTLET if the user
     *                           already owns an outlet
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID createForApprovedApplication(long vendorUserId, String name, String description, String location,
                                             String contactPhone, String contactEmail) {
        if (outlets.findByVendorUserId(vendorUserId).isPresent()) {
            throw vendorAlreadyHasOutlet();
        }
        Outlet outlet = new Outlet(vendorUserId, name, location, clock);
        outlet.updateDetails(description, location, contactPhone, contactEmail, clock);
        saveAndFlush(outlet);
        return outlet.getId();
    }

    // ------------------------------------------------------------------ vendor: own outlet

    @PreAuthorize("hasRole('VENDOR')")
    @Transactional(readOnly = true)
    public VendorOutletResponse getOwn(long vendorUserId) {
        return VendorOutletResponse.from(ownOutlet(vendorUserId), clock.instant());
    }

    @PreAuthorize("hasRole('VENDOR')")
    @Transactional
    public VendorOutletResponse updateOwnDetails(long vendorUserId, UpdateOutletDetailsRequest request) {
        Outlet outlet = ownOutlet(vendorUserId);
        requireVersion(outlet, request.version());
        String name = request.name().strip();
        if (!name.equals(outlet.getName())) {
            outlet.rename(name, clock);
        }
        outlet.updateDetails(strip(request.description()), request.location().strip(), strip(request.contactPhone()),
                strip(request.contactEmail()), clock);
        saveAndFlush(outlet);
        return VendorOutletResponse.from(outlet, clock.instant());
    }

    @PreAuthorize("hasRole('VENDOR')")
    @Transactional(readOnly = true)
    public OperatingHoursView getOwnHours(long vendorUserId) {
        return OperatingHoursView.from(ownOutlet(vendorUserId));
    }

    @PreAuthorize("hasRole('VENDOR')")
    @Transactional
    public OperatingHoursView replaceOwnHours(long vendorUserId, UpdateOperatingHoursRequest request) {
        Outlet outlet = ownOutlet(vendorUserId);
        requireVersion(outlet, request.version());
        Map<DayOfWeek, OperatingHours> week = new EnumMap<>(DayOfWeek.class);
        for (UpdateOperatingHoursRequest.Day day : request.hours()) {
            week.put(DayOfWeek.of(day.dayOfWeek()), new OperatingHours(day.opensAt(), day.closesAt()));
        }
        outlet.replaceOperatingHours(week, clock);
        saveAndFlush(outlet);
        return OperatingHoursView.from(outlet);
    }

    /** Temporarily closes the outlet regardless of its hours. Does not change the administrative status. */
    @PreAuthorize("hasRole('VENDOR')")
    @Transactional
    public VendorOutletResponse closeOwn(long vendorUserId, long expectedVersion) {
        Outlet outlet = ownOutlet(vendorUserId);
        requireVersion(outlet, expectedVersion);
        if (outlet.isManuallyClosed()) {
            throw new ConflictException(Reason.INVALID_STATE, "The outlet is already closed");
        }
        outlet.closeManually(clock);
        saveAndFlush(outlet);
        return VendorOutletResponse.from(outlet, clock.instant());
    }

    /** Ends a manual closure; the outlet is open again according to its hours (and its administrative status). */
    @PreAuthorize("hasRole('VENDOR')")
    @Transactional
    public VendorOutletResponse reopenOwn(long vendorUserId, long expectedVersion) {
        Outlet outlet = ownOutlet(vendorUserId);
        requireVersion(outlet, expectedVersion);
        if (!outlet.isManuallyClosed()) {
            throw new ConflictException(Reason.INVALID_STATE, "The outlet is not manually closed");
        }
        outlet.reopenManually(clock);
        saveAndFlush(outlet);
        return VendorOutletResponse.from(outlet, clock.instant());
    }

    // ------------------------------------------------------------------ administrator

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public PageResponse<AdminOutletResponse> list(OutletStatus status, int page, int size) {
        PageRequest pageRequest = PageRequest.of(page, size);
        Page<Outlet> found = status == null ? outlets.findAllByName(pageRequest)
                : outlets.findAllByName(status, pageRequest);
        return PageResponse.of(found, AdminOutletResponse::from);
    }

    /** Hides the outlet from public discovery. Audited. Does not change the vendor's manual-closure flag. */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public AdminOutletResponse suspend(long adminUserId, UUID outletId, long expectedVersion) {
        Outlet outlet = outlets.findById(outletId).orElseThrow(OutletService::notFound);
        requireVersion(outlet, expectedVersion);
        if (outlet.getStatus() == OutletStatus.SUSPENDED) {
            throw new ConflictException(Reason.INVALID_STATE, "The outlet is already suspended");
        }
        outlet.suspend(clock);
        saveAndFlush(outlet);
        audit.record(adminUserId, AdminAuditAction.OUTLET_SUSPENDED, outletId);
        return AdminOutletResponse.from(outlet);
    }

    /** Makes a suspended outlet ACTIVE again. Audited. */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public AdminOutletResponse reinstate(long adminUserId, UUID outletId, long expectedVersion) {
        Outlet outlet = outlets.findById(outletId).orElseThrow(OutletService::notFound);
        requireVersion(outlet, expectedVersion);
        if (outlet.getStatus() == OutletStatus.ACTIVE) {
            throw new ConflictException(Reason.INVALID_STATE, "The outlet is not suspended");
        }
        outlet.reinstate(clock);
        saveAndFlush(outlet);
        audit.record(adminUserId, AdminAuditAction.OUTLET_REINSTATED, outletId);
        return AdminOutletResponse.from(outlet);
    }

    // ------------------------------------------------------------------ helpers

    private Outlet ownOutlet(long vendorUserId) {
        return outlets.findByVendorUserId(vendorUserId).orElseThrow(OutletService::notFound);
    }

    private static void requireVersion(Outlet outlet, long expectedVersion) {
        if (outlet.getVersion() != expectedVersion) {
            throw ConflictException.staleVersion();
        }
    }

    /** Writes now, so optimistic-lock and uniqueness failures are reported by this method, never at commit. */
    private void saveAndFlush(Outlet outlet) {
        try {
            outlets.saveAndFlush(outlet);
        } catch (DataIntegrityViolationException e) {
            if (DatabaseConstraints.isViolationOf(e, OutletRepository.NAME_UNIQUE_INDEX)) {
                throw new ConflictException(Reason.OUTLET_NAME_TAKEN, "Another outlet already uses this name");
            }
            if (DatabaseConstraints.isViolationOf(e, OutletRepository.VENDOR_UNIQUE_CONSTRAINT)) {
                throw vendorAlreadyHasOutlet();
            }
            log.warn("Unexpected integrity violation for outlet {}: {}", outlet.getId(),
                    DatabaseConstraints.violatedConstraint(e));
            throw e;
        }
    }

    private static ConflictException vendorAlreadyHasOutlet() {
        return new ConflictException(Reason.VENDOR_ALREADY_HAS_OUTLET, "This user already owns an outlet");
    }

    private static String strip(String value) {
        return value == null ? null : value.strip();
    }

    private static ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Outlet not found");
    }
}
