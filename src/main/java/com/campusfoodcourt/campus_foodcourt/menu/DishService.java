package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.common.DatabaseConstraints;
import com.campusfoodcourt.campus_foodcourt.common.PageResponse;
import com.campusfoodcourt.campus_foodcourt.exception.ConflictException;
import com.campusfoodcourt.campus_foodcourt.exception.ConflictException.Reason;
import com.campusfoodcourt.campus_foodcourt.exception.ResourceNotFoundException;
import com.campusfoodcourt.campus_foodcourt.menu.dto.CreateDishRequest;
import com.campusfoodcourt.campus_foodcourt.menu.dto.DishAvailabilityRequest;
import com.campusfoodcourt.campus_foodcourt.menu.dto.DishStockRequest;
import com.campusfoodcourt.campus_foodcourt.menu.dto.UpdateDishRequest;
import com.campusfoodcourt.campus_foodcourt.menu.dto.VendorDishResponse;
import com.campusfoodcourt.campus_foodcourt.outlets.Outlet;
import com.campusfoodcourt.campus_foodcourt.outlets.OutletRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.availableForOrdering;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.inCategory;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.matching;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.notDeleted;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.ofOutlet;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.orderedBy;

/**
 * Dishes of the vendor's own outlet.
 *
 * <h2>Ownership</h2>
 * The outlet is always resolved from the authenticated vendor's user id. A dish is only ever looked up together with
 * that outlet's id, and so is a category named in a request; another vendor's dish or category is answered exactly
 * like a missing one (404). The composite foreign key {@code (outlet_id, category_id)} enforces the category rule in
 * the database as well.
 *
 * <h2>Lifecycle</h2>
 * Availability (the vendor's on/off switch) and stock are independent and have their own operations. Deleting is a
 * soft deletion: the row stays (reviews may reference it), the dish disappears everywhere, its name becomes free, and
 * any further change to it is a 404. Reserving and deducting stock for orders is not part of this service.
 *
 * <h2>Concurrency</h2>
 * Every change carries the version the client last saw: 409 STALE_VERSION if it is not current, also when a concurrent
 * change commits between the check and the write (JPA {@code @Version}). Changes are flushed inside the method, so
 * database rule violations are mapped here to stable 409 codes. A request that changes nothing writes nothing.
 * <p>
 * A request that puts a dish into a category locks that category ({@code FOR KEY SHARE}) before writing the dish, the
 * same category-before-dish order a category delete uses; see {@link #requireOwnCategory}.
 */
@Service
public class DishService {

    private static final Logger log = LoggerFactory.getLogger(DishService.class);

    private final DishRepository dishes;
    private final MenuCategoryRepository categories;
    private final OutletRepository outlets;
    private final Clock clock;

    public DishService(DishRepository dishes, MenuCategoryRepository categories, OutletRepository outlets,
                       Clock clock) {
        this.dishes = dishes;
        this.categories = categories;
        this.outlets = outlets;
        this.clock = clock;
    }

    /**
     * The vendor's current dishes, including unavailable ones, excluding deleted ones.
     *
     * @param available {@code true}/{@code false} filters on {@link Dish#isAvailableForOrdering()}; {@code null} = all
     */
    @PreAuthorize("hasRole('VENDOR')")
    @Transactional(readOnly = true)
    public PageResponse<VendorDishResponse> list(long vendorUserId, String q, UUID categoryId, Boolean available,
                                                 DishSort sort, int page, int size) {
        Specification<Dish> spec = notDeleted().and(ofOutlet(ownOutlet(vendorUserId).getId()));
        if (q != null) {
            spec = spec.and(matching(q));
        }
        if (categoryId != null) {
            spec = spec.and(inCategory(categoryId));
        }
        if (available != null) {
            spec = spec.and(availableForOrdering(available));
        }
        spec = spec.and(orderedBy(sort == null ? DishSort.NAME : sort));
        return PageResponse.of(dishes.findAll(spec, PageRequest.of(page, size)), VendorDishResponse::from);
    }

    @PreAuthorize("hasRole('VENDOR')")
    @Transactional(readOnly = true)
    public VendorDishResponse get(long vendorUserId, UUID dishId) {
        return VendorDishResponse.from(ownDish(ownOutlet(vendorUserId).getId(), dishId));
    }

    @PreAuthorize("hasRole('VENDOR')")
    @Transactional
    public VendorDishResponse create(long vendorUserId, CreateDishRequest request) {
        Outlet outlet = ownOutlet(vendorUserId);
        if (request.categoryId() != null) {
            requireOwnCategory(outlet.getId(), request.categoryId());
        }
        Dish dish = new Dish(outlet, request.name(), request.pricePaise(), request.dietaryType(), clock);
        dish.describe(request.description(), clock);
        if (request.categoryId() != null) {
            dish.assignCategory(request.categoryId(), clock);
        }
        if (Boolean.FALSE.equals(request.available())) {
            dish.markUnavailable(clock);
        }
        if (request.stockQuantity() != null) {
            dish.trackStock(request.stockQuantity(), clock);
        }
        saveAndFlush(dish);
        return VendorDishResponse.from(dish);
    }

    /** Replaces the details: name, description, price, dietary type and category (omitted category = uncategorised). */
    @PreAuthorize("hasRole('VENDOR')")
    @Transactional
    public VendorDishResponse update(long vendorUserId, UUID dishId, UpdateDishRequest request) {
        UUID outletId = ownOutlet(vendorUserId).getId();
        Dish dish = ownDish(outletId, dishId);
        requireVersion(dish, request.version());
        if (request.categoryId() != null && !request.categoryId().equals(dish.getCategoryId())) {
            requireOwnCategory(outletId, request.categoryId());
        }
        boolean changed = false;
        if (!request.name().equals(dish.getName())) {
            dish.rename(request.name(), clock);
            changed = true;
        }
        if (!Objects.equals(blankToNull(request.description()), dish.getDescription())) {
            dish.describe(request.description(), clock);
            changed = true;
        }
        if (request.pricePaise() != dish.getPricePaise()) {
            dish.changePrice(request.pricePaise(), clock);
            changed = true;
        }
        if (request.dietaryType() != dish.getDietaryType()) {
            dish.changeDietaryType(request.dietaryType(), clock);
            changed = true;
        }
        if (!Objects.equals(request.categoryId(), dish.getCategoryId())) {
            dish.assignCategory(request.categoryId(), clock);
            changed = true;
        }
        if (changed) {
            saveAndFlush(dish);
        }
        return VendorDishResponse.from(dish);
    }

    /** Switches the dish on or off. Setting the current value again is accepted and changes nothing. */
    @PreAuthorize("hasRole('VENDOR')")
    @Transactional
    public VendorDishResponse setAvailability(long vendorUserId, UUID dishId, DishAvailabilityRequest request) {
        Dish dish = ownDish(ownOutlet(vendorUserId).getId(), dishId);
        requireVersion(dish, request.version());
        if (request.available() != dish.isAvailable()) {
            if (request.available()) {
                dish.markAvailable(clock);
            } else {
                dish.markUnavailable(clock);
            }
            saveAndFlush(dish);
        }
        return VendorDishResponse.from(dish);
    }

    /**
     * Sets the vendor's stock count, or stops tracking stock ({@code null}). This is an absolute value entered by the
     * vendor; reserving and deducting stock for orders belongs to the ordering milestones.
     */
    @PreAuthorize("hasRole('VENDOR')")
    @Transactional
    public VendorDishResponse setStock(long vendorUserId, UUID dishId, DishStockRequest request) {
        Dish dish = ownDish(ownOutlet(vendorUserId).getId(), dishId);
        requireVersion(dish, request.version());
        if (!Objects.equals(request.stockQuantity(), dish.getStockQuantity())) {
            if (request.stockQuantity() == null) {
                dish.stopTrackingStock(clock);
            } else {
                dish.trackStock(request.stockQuantity(), clock);
            }
            saveAndFlush(dish);
        }
        return VendorDishResponse.from(dish);
    }

    /** Soft deletion; the dish's name becomes free for a new dish. A deleted dish is a 404 from then on. */
    @PreAuthorize("hasRole('VENDOR')")
    @Transactional
    public void delete(long vendorUserId, UUID dishId, long expectedVersion) {
        Dish dish = ownDish(ownOutlet(vendorUserId).getId(), dishId);
        requireVersion(dish, expectedVersion);
        dish.softDelete(clock);
        saveAndFlush(dish);
    }

    // ------------------------------------------------------------------ helpers

    private Outlet ownOutlet(long vendorUserId) {
        return outlets.findByVendorUserId(vendorUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Outlet not found"));
    }

    private Dish ownDish(UUID outletId, UUID dishId) {
        return dishes.findByIdAndOutlet_IdAndDeletedAtIsNull(dishId, outletId).orElseThrow(DishService::dishNotFound);
    }

    /**
     * Checks that the category belongs to the outlet and locks it {@code FOR KEY SHARE} for the rest of the
     * transaction, <b>before</b> the dish row is written. Every menu operation thereby locks a category before any dish
     * (a category delete does the same), so a delete and a move cannot wait for each other in opposite orders. A
     * category being deleted is waited for and then found missing (404).
     */
    private void requireOwnCategory(UUID outletId, UUID categoryId) {
        if (categories.findByIdAndOutletIdForKeyShare(categoryId, outletId).isEmpty()) {
            throw MenuCategoryService.categoryNotFound();
        }
    }

    private static void requireVersion(Dish dish, long expectedVersion) {
        if (dish.getVersion() != expectedVersion) {
            throw ConflictException.staleVersion();
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /** Writes now, so database rule violations are mapped here, never surfacing at commit. */
    private void saveAndFlush(Dish dish) {
        try {
            dishes.saveAndFlush(dish);
        } catch (DataIntegrityViolationException e) {
            if (DatabaseConstraints.isViolationOf(e, DishRepository.NAME_UNIQUE_INDEX)) {
                throw new ConflictException(Reason.DISH_NAME_TAKEN,
                        "Another dish of this outlet already uses this name");
            }
            if (DatabaseConstraints.isViolationOf(e, DishRepository.CATEGORY_FOREIGN_KEY)) {
                // Backstop only: the category is locked before the dish is written (requireOwnCategory), so a
                // concurrent delete is normally seen there.
                throw MenuCategoryService.categoryNotFound();
            }
            if (DatabaseConstraints.isViolationOf(e, DishRepository.PRICE_CEILING_CHECK)) {
                // Only possible for an active dish created before the ceiling existed: every request price is
                // validated, and soft deletion is exempt from the CHECK.
                throw new ConflictException(Reason.PRICE_OUT_OF_RANGE, "The dish's current price is above the"
                        + " maximum of Rs 10,000. Change the price before making other changes.");
            }
            log.warn("Unexpected integrity violation for dish {}: {}", dish.getId(),
                    DatabaseConstraints.violatedConstraint(e));
            throw e;
        }
    }

    private static ResourceNotFoundException dishNotFound() {
        return new ResourceNotFoundException("Dish not found");
    }
}
