package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.entity.AccountStatus;
import com.campusfoodcourt.campus_foodcourt.entity.User;
import com.campusfoodcourt.campus_foodcourt.outlets.Outlet;
import com.campusfoodcourt.campus_foodcourt.outlets.OutletStatus;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Building blocks of dish queries. Combined by the services; each one is a single, named rule so the public and the
 * vendor listings provably use the same definitions.
 */
final class DishSpecifications {

    /** Escape character for LIKE patterns built from user input. */
    private static final char LIKE_ESCAPE = '\\';

    private DishSpecifications() {
    }

    static Specification<Dish> notDeleted() {
        return (root, query, cb) -> cb.isNull(root.get("deletedAt"));
    }

    static Specification<Dish> ofOutlet(UUID outletId) {
        return (root, query, cb) -> cb.equal(root.get("outlet").get("id"), outletId);
    }

    /**
     * Public visibility, the same rule as outlet discovery ({@code OutletRepository.PUBLICLY_VISIBLE}): the dish's
     * outlet is ACTIVE and its owner's account is ACTIVE. The outlet is fetched in the same query (it is needed for the
     * response), so a page of dishes never loads outlets one by one.
     */
    static Specification<Dish> publiclyVisible() {
        return (root, query, cb) -> {
            Join<Dish, Outlet> outlet = outletJoin(root, query);
            Subquery<Integer> activeOwner = query.subquery(Integer.class);
            Root<User> user = activeOwner.from(User.class);
            activeOwner.select(cb.literal(1)).where(
                    cb.equal(user.get("id"), outlet.get("vendorUserId")),
                    cb.equal(user.get("accountStatus"), AccountStatus.ACTIVE));
            return cb.and(cb.equal(outlet.get("status"), OutletStatus.ACTIVE), cb.exists(activeOwner));
        };
    }

    /**
     * {@link Dish#isAvailableForOrdering()} in SQL: switched on, and stock untracked or at least one unit left.
     * {@code false} selects the complement: switched off, or tracked and sold out (stock is never negative).
     */
    static Specification<Dish> availableForOrdering(boolean available) {
        return (root, query, cb) -> {
            Expression<Integer> stock = root.get("stockQuantity");
            Predicate orderable = cb.and(cb.isTrue(root.get("available")),
                    cb.or(cb.isNull(stock), cb.greaterThan(stock, 0)));
            if (available) {
                return orderable;
            }
            return cb.or(cb.isFalse(root.get("available")), cb.and(cb.isNotNull(stock), cb.lessThanOrEqualTo(stock, 0)));
        };
    }

    static Specification<Dish> inCategory(UUID categoryId) {
        return (root, query, cb) -> cb.equal(root.get("categoryId"), categoryId);
    }

    static Specification<Dish> withDietaryType(DietaryType dietaryType) {
        return (root, query, cb) -> cb.equal(root.get("dietaryType"), dietaryType);
    }

    static Specification<Dish> priceAtLeast(long minPaise) {
        return (root, query, cb) -> cb.greaterThanOrEqualTo(root.get("pricePaise"), minPaise);
    }

    static Specification<Dish> priceAtMost(long maxPaise) {
        return (root, query, cb) -> cb.lessThanOrEqualTo(root.get("pricePaise"), maxPaise);
    }

    /**
     * Case-insensitive substring search in the name or the description. The search text is escaped, so {@code %},
     * {@code _} and {@code \} match themselves instead of acting as wildcards (a search for "50%" must not match
     * everything). Not index-assisted: adequate for a campus-sized catalogue; see docs/menu-management.md.
     */
    static Specification<Dish> matching(String text) {
        String pattern = "%" + escapeLike(text.toLowerCase(Locale.ROOT)) + "%";
        return (root, query, cb) -> cb.or(
                cb.like(cb.lower(root.get("name")), pattern, LIKE_ESCAPE),
                cb.like(cb.lower(root.get("description")), pattern, LIKE_ESCAPE));
    }

    /**
     * Sort order. Applied inside the specification because the name order is on {@code lower(name)}, which a Spring
     * Data {@code Sort} cannot express for criteria queries. Skipped for the count query, which must not be ordered.
     */
    static Specification<Dish> orderedBy(DishSort sort) {
        return (root, query, cb) -> {
            if (!isCountQuery(query)) {
                List<Order> orders = new ArrayList<>();
                switch (sort) {
                    case PRICE_ASC -> orders.add(cb.asc(root.get("pricePaise")));
                    case PRICE_DESC -> orders.add(cb.desc(root.get("pricePaise")));
                    case NAME -> {
                        // name order only, added below
                    }
                }
                orders.add(cb.asc(cb.lower(root.get("name"))));
                orders.add(cb.asc(root.get("id")));
                query.orderBy(orders);
            }
            return null; // no restriction
        };
    }

    static String escapeLike(String text) {
        StringBuilder escaped = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            if (c == LIKE_ESCAPE || c == '%' || c == '_') {
                escaped.append(LIKE_ESCAPE);
            }
            escaped.append(c);
        }
        return escaped.toString();
    }

    /**
     * The outlet join: a fetch join for the result query (the outlet's name is part of the response), a plain join for
     * the count query, where a fetch join is not allowed.
     */
    @SuppressWarnings("unchecked")
    private static Join<Dish, Outlet> outletJoin(Root<Dish> root, CriteriaQuery<?> query) {
        if (isCountQuery(query)) {
            return root.join("outlet", JoinType.INNER);
        }
        return (Join<Dish, Outlet>) root.<Dish, Outlet>fetch("outlet", JoinType.INNER);
    }

    private static boolean isCountQuery(CriteriaQuery<?> query) {
        Class<?> type = query.getResultType();
        return Long.class.equals(type) || long.class.equals(type);
    }
}
