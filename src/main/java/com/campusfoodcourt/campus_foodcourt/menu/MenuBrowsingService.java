package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.common.PageResponse;
import com.campusfoodcourt.campus_foodcourt.exception.ResourceNotFoundException;
import com.campusfoodcourt.campus_foodcourt.menu.dto.DishSearchParameters;
import com.campusfoodcourt.campus_foodcourt.menu.dto.PublicCategoryResponse;
import com.campusfoodcourt.campus_foodcourt.menu.dto.PublicDishResponse;
import com.campusfoodcourt.campus_foodcourt.outlets.OutletRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.availableForOrdering;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.inCategory;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.matching;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.notDeleted;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.ofOutlet;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.orderedBy;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.priceAtLeast;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.priceAtMost;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.publiclyVisible;
import static com.campusfoodcourt.campus_foodcourt.menu.DishSpecifications.withDietaryType;

/**
 * Public, unauthenticated menu browsing and dish search (approved decision D2).
 * <p>
 * Visibility follows outlet discovery exactly: only dishes of outlets that are ACTIVE and whose owner's account is
 * ACTIVE, and never deleted dishes. Anything else is indistinguishable from something that does not exist (404, or
 * simply absent from a list). Unavailable dishes are listed, marked {@code available: false}, so students can see the
 * full menu; the exact stock count is never exposed.
 * <p>
 * A page of dishes is built with a fixed number of queries: the page (outlets fetched in the same query), the count,
 * and one query for the names of the categories on the page.
 */
@Service
public class MenuBrowsingService {

    private final DishRepository dishes;
    private final MenuCategoryRepository categories;
    private final OutletRepository outlets;

    public MenuBrowsingService(DishRepository dishes, MenuCategoryRepository categories, OutletRepository outlets) {
        this.dishes = dishes;
        this.categories = categories;
        this.outlets = outlets;
    }

    /** The menu sections of a publicly visible outlet, in menu order; 404 for an unknown or hidden outlet. */
    @Transactional(readOnly = true)
    public List<PublicCategoryResponse> categories(UUID outletId) {
        if (outlets.findPubliclyVisibleById(outletId).isEmpty()) {
            throw new ResourceNotFoundException("Outlet not found");
        }
        return categories.findMenuOrder(outletId).stream().map(PublicCategoryResponse::from).toList();
    }

    /** Dish search across all visible outlets, or within one with {@code outletId}. */
    @Transactional(readOnly = true)
    public PageResponse<PublicDishResponse> search(DishSearchParameters filters, int page, int size) {
        Specification<Dish> spec = notDeleted().and(publiclyVisible());
        if (filters.outletId() != null) {
            spec = spec.and(ofOutlet(filters.outletId()));
        }
        if (filters.categoryId() != null) {
            spec = spec.and(inCategory(filters.categoryId()));
        }
        if (filters.q() != null) {
            spec = spec.and(matching(filters.q()));
        }
        if (filters.dietaryType() != null) {
            spec = spec.and(withDietaryType(filters.dietaryType()));
        }
        if (filters.available() != null) {
            spec = spec.and(availableForOrdering(filters.available()));
        }
        if (filters.minPricePaise() != null) {
            spec = spec.and(priceAtLeast(filters.minPricePaise()));
        }
        if (filters.maxPricePaise() != null) {
            spec = spec.and(priceAtMost(filters.maxPricePaise()));
        }
        spec = spec.and(orderedBy(filters.sortOrDefault()));

        Page<Dish> found = dishes.findAll(spec, PageRequest.of(page, size));
        Map<UUID, String> categoryNames = categoryNames(found.getContent());
        return PageResponse.of(found, d -> PublicDishResponse.from(d, categoryName(categoryNames, d)));
    }

    /** One dish; 404 if unknown, deleted, or its outlet is not publicly visible. */
    @Transactional(readOnly = true)
    public PublicDishResponse get(UUID dishId) {
        Specification<Dish> spec = notDeleted().and(publiclyVisible())
                .and((root, query, cb) -> cb.equal(root.get("id"), dishId));
        Dish dish = dishes.findOne(spec).orElseThrow(() -> new ResourceNotFoundException("Dish not found"));
        return PublicDishResponse.from(dish, categoryName(categoryNames(List.of(dish)), dish));
    }

    private static String categoryName(Map<UUID, String> names, Dish dish) {
        return dish.getCategoryId() == null ? null : names.get(dish.getCategoryId());
    }

    /** Names of the categories used by these dishes, loaded with one query (none if no dish is categorised). */
    private Map<UUID, String> categoryNames(Collection<Dish> page) {
        List<UUID> ids = page.stream().map(Dish::getCategoryId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return categories.findByIdIn(ids).stream()
                .collect(Collectors.toMap(MenuCategory::getId, MenuCategory::getName));
    }
}
