package com.campusfoodcourt.campus_foodcourt.menu;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MenuCategoryRepository extends JpaRepository<MenuCategory, UUID> {

    /** Case-insensitive unique index on (outlet_id, lower(name)) (V11). */
    String NAME_UNIQUE_INDEX = "uk_menu_categories_outlet_name_lower";

    /** All categories of an outlet in menu order: display order, then name ignoring case, then id (stable). */
    @Query("select c from MenuCategory c where c.outletId = :outletId"
            + " order by c.displayOrder asc, lower(c.name) asc, c.id asc")
    List<MenuCategory> findMenuOrder(@Param("outletId") UUID outletId);

    /** A category only if it belongs to the given outlet: another outlet's category is indistinguishable from none. */
    Optional<MenuCategory> findByIdAndOutletId(UUID id, UUID outletId);

    long countByOutletId(UUID outletId);

    /**
     * The category, only if it belongs to the given outlet, locked {@code FOR KEY SHARE} for the rest of the
     * transaction. Used before a dish is put into the category, so the category is locked <b>before</b> the dish row
     * (the order a category delete uses too). It conflicts only with {@code FOR UPDATE}: it waits for a delete of the
     * category and then finds no row; it never blocks other assignments or renames. The foreign-key check of the dish
     * write later takes the same lock again, which this transaction then already holds.
     */
    @Query(value = "select * from menu_categories where id = :id and outlet_id = :outletId for key share",
            nativeQuery = true)
    Optional<MenuCategory> findByIdAndOutletIdForKeyShare(@Param("id") UUID id, @Param("outletId") UUID outletId);

    /**
     * Locks the category with {@code FOR UPDATE} before it is deleted. A concurrent request that puts a dish into this
     * category first takes {@code FOR KEY SHARE} on it ({@link #findByIdAndOutletIdForKeyShare}), which conflicts only
     * with {@code FOR UPDATE}: that request therefore waits, and after the delete commits it finds the category gone
     * (404) instead of leaving a dangling reference. If the assignment got its lock first, this query waits for it to
     * commit, and the delete then clears that dish's category too.
     * <p>
     * Lock order: the delete locks the category, then the rows of the dishes in it ({@code FOR NO KEY UPDATE}, by its
     * bulk {@code UPDATE}); an assignment locks the category, then the dish row. Both take the category first, so they
     * cannot deadlock each other. A deadlock that still occurs (SQLSTATE 40P01) is answered 409
     * {@code CONCURRENT_UPDATE} by {@code GlobalExceptionHandler}.
     * <p>
     * Native SQL on purpose: JPA's {@code PESSIMISTIC_WRITE} is rendered by Hibernate as {@code FOR NO KEY UPDATE} on
     * PostgreSQL, which does <b>not</b> conflict with {@code FOR KEY SHARE} and would let the assignment through.
     */
    @Query(value = "select * from menu_categories where id = :id and outlet_id = :outletId for update",
            nativeQuery = true)
    Optional<MenuCategory> findByIdAndOutletIdForUpdate(@Param("id") UUID id, @Param("outletId") UUID outletId);

    /** Names of the given categories, for building a page of dishes with one query instead of one per dish. */
    List<MenuCategory> findByIdIn(Collection<UUID> ids);
}
