package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.common.DatabaseConstraints;
import com.campusfoodcourt.campus_foodcourt.common.Timestamps;
import com.campusfoodcourt.campus_foodcourt.exception.ConflictException;
import com.campusfoodcourt.campus_foodcourt.exception.ConflictException.Reason;
import com.campusfoodcourt.campus_foodcourt.exception.ResourceNotFoundException;
import com.campusfoodcourt.campus_foodcourt.menu.dto.CreateCategoryRequest;
import com.campusfoodcourt.campus_foodcourt.menu.dto.UpdateCategoryRequest;
import com.campusfoodcourt.campus_foodcourt.menu.dto.VendorCategoryResponse;
import com.campusfoodcourt.campus_foodcourt.outlets.Outlet;
import com.campusfoodcourt.campus_foodcourt.outlets.OutletRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

/**
 * Menu categories of the vendor's own outlet.
 *
 * <h2>Ownership</h2>
 * The outlet is always resolved from the authenticated vendor's user id; a category is only ever looked up together
 * with that outlet's id, so another vendor's category is answered exactly like a missing one (404).
 *
 * <h2>Concurrency</h2>
 * <ul>
 *   <li>Changes carry the version the client last saw; a different current version is a 409 (and JPA's
 *       {@code @Version} catches a change that commits between that check and the write).</li>
 *   <li>Creating locks the outlet row, so the {@value MenuCategory#MAX_PER_OUTLET}-category limit holds even for
 *       concurrent requests.</li>
 *   <li>Deleting locks the category row first ({@code FOR UPDATE}, see
 *       {@link MenuCategoryRepository#findByIdAndOutletIdForUpdate}). A concurrent request assigning a dish to it waits
 *       for that lock (it takes {@code FOR KEY SHARE} on the category before writing the dish) and then finds the
 *       category gone (404); an assignment that got there first is waited for and then cleared. Either way no dish is
 *       left pointing at a deleted category.</li>
 *   <li>Renaming or reordering takes {@code FOR NO KEY UPDATE} on the category through its {@code UPDATE}, which waits
 *       for a delete's {@code FOR UPDATE}; once the delete commits, the update matches no row and is a 409
 *       {@code STALE_VERSION}.</li>
 *   <li>Deletes and dish assignments both lock the category before any dish row, so they cannot deadlock each other
 *       (see {@link MenuCategoryRepository#findByIdAndOutletIdForUpdate}).</li>
 * </ul>
 */
@Service
public class MenuCategoryService {

    private static final Logger log = LoggerFactory.getLogger(MenuCategoryService.class);

    private final MenuCategoryRepository categories;
    private final DishRepository dishes;
    private final OutletRepository outlets;
    private final Clock clock;

    public MenuCategoryService(MenuCategoryRepository categories, DishRepository dishes, OutletRepository outlets,
                               Clock clock) {
        this.categories = categories;
        this.dishes = dishes;
        this.outlets = outlets;
        this.clock = clock;
    }

    /** All categories of the vendor's outlet in menu order (at most {@value MenuCategory#MAX_PER_OUTLET}). */
    @PreAuthorize("hasRole('VENDOR')")
    @Transactional(readOnly = true)
    public List<VendorCategoryResponse> list(long vendorUserId) {
        return categories.findMenuOrder(ownOutlet(vendorUserId).getId()).stream()
                .map(VendorCategoryResponse::from).toList();
    }

    @PreAuthorize("hasRole('VENDOR')")
    @Transactional
    public VendorCategoryResponse create(long vendorUserId, CreateCategoryRequest request) {
        // Lock first, count second: a concurrent creation waits here and then sees this one's row.
        Outlet outlet = outlets.findByVendorUserIdForUpdate(vendorUserId).orElseThrow(MenuCategoryService::outletNotFound);
        if (categories.countByOutletId(outlet.getId()) >= MenuCategory.MAX_PER_OUTLET) {
            throw new ConflictException(Reason.CATEGORY_LIMIT_REACHED,
                    "An outlet can have at most " + MenuCategory.MAX_PER_OUTLET + " menu categories");
        }
        MenuCategory category = new MenuCategory(outlet.getId(), request.name(), request.displayOrderOrDefault(),
                clock);
        saveAndFlush(category);
        return VendorCategoryResponse.from(category);
    }

    /** Renames and/or reorders. A request that changes nothing writes nothing (the version stays the same). */
    @PreAuthorize("hasRole('VENDOR')")
    @Transactional
    public VendorCategoryResponse update(long vendorUserId, UUID categoryId, UpdateCategoryRequest request) {
        UUID outletId = ownOutlet(vendorUserId).getId();
        MenuCategory category = categories.findByIdAndOutletId(categoryId, outletId)
                .orElseThrow(MenuCategoryService::categoryNotFound);
        requireVersion(category.getVersion(), request.version());
        boolean changed = false;
        if (!request.name().equals(category.getName())) {
            category.rename(request.name(), clock);
            changed = true;
        }
        if (request.displayOrder() != category.getDisplayOrder()) {
            category.changeDisplayOrder(request.displayOrder(), clock);
            changed = true;
        }
        if (changed) {
            saveAndFlush(category);
        }
        return VendorCategoryResponse.from(category);
    }

    /**
     * Deletes the category; its dishes become uncategorised in the same transaction (approved decision D3). Dishes are
     * never deleted or hidden by this. Soft-deleted dishes lose the reference too, which the foreign key requires.
     */
    @PreAuthorize("hasRole('VENDOR')")
    @Transactional
    public void delete(long vendorUserId, UUID categoryId, long expectedVersion) {
        UUID outletId = ownOutlet(vendorUserId).getId();
        MenuCategory category = categories.findByIdAndOutletIdForUpdate(categoryId, outletId)
                .orElseThrow(MenuCategoryService::categoryNotFound);
        requireVersion(category.getVersion(), expectedVersion);
        int uncategorised = dishes.clearCategory(categoryId, Timestamps.now(clock));
        categories.deleteById(categoryId);
        categories.flush();
        log.debug("Deleted category {} of outlet {}; {} dishes are now uncategorised", categoryId, outletId,
                uncategorised);
    }

    // ------------------------------------------------------------------ helpers

    private Outlet ownOutlet(long vendorUserId) {
        return outlets.findByVendorUserId(vendorUserId).orElseThrow(MenuCategoryService::outletNotFound);
    }

    private static void requireVersion(long current, long expected) {
        if (current != expected) {
            throw ConflictException.staleVersion();
        }
    }

    /** Writes now, so uniqueness and optimistic-lock failures are reported by this method, never at commit. */
    private void saveAndFlush(MenuCategory category) {
        try {
            categories.saveAndFlush(category);
        } catch (DataIntegrityViolationException e) {
            if (DatabaseConstraints.isViolationOf(e, MenuCategoryRepository.NAME_UNIQUE_INDEX)) {
                throw new ConflictException(Reason.CATEGORY_NAME_TAKEN,
                        "Another category of this outlet already uses this name");
            }
            log.warn("Unexpected integrity violation for menu category {}: {}", category.getId(),
                    DatabaseConstraints.violatedConstraint(e));
            throw e;
        }
    }

    private static ResourceNotFoundException outletNotFound() {
        return new ResourceNotFoundException("Outlet not found");
    }

    static ResourceNotFoundException categoryNotFound() {
        return new ResourceNotFoundException("Category not found");
    }
}
