package com.campusfoodcourt.campus_foodcourt.menu;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Dishes. Filtered, sorted and paged listings use {@link DishSpecifications} (the filters are optional, so the query is
 * built from the ones actually given).
 */
public interface DishRepository extends JpaRepository<Dish, UUID>, JpaSpecificationExecutor<Dish> {

    /** Partial unique index on (outlet_id, lower(name)) for dishes that are not soft-deleted (V5). */
    String NAME_UNIQUE_INDEX = "uk_dishes_outlet_name_lower_active";
    /** Composite foreign key (outlet_id, category_id) -> menu_categories (V11). */
    String CATEGORY_FOREIGN_KEY = "fk_dishes_category";
    /** Price ceiling CHECK for dishes that are not soft-deleted, added NOT VALID (V11). */
    String PRICE_CEILING_CHECK = "ck_dishes_price_max";

    /**
     * Current (not soft-deleted) menu of an outlet. "Outlet_Id" explicitly traverses dish.outlet.id; without the
     * underscore Spring Data would resolve the convenience getter {@code Dish.getOutletId()} as a property.
     */
    List<Dish> findByOutlet_IdAndDeletedAtIsNullOrderByNameAsc(UUID outletId);

    Optional<Dish> findByIdAndDeletedAtIsNull(UUID id);

    /** A current dish only if it belongs to the given outlet: another outlet's dish is indistinguishable from none. */
    Optional<Dish> findByIdAndOutlet_IdAndDeletedAtIsNull(UUID id, UUID outletId);

    /**
     * Removes a category from every dish that uses it, including soft-deleted dishes (their reference would otherwise
     * block deleting the category, ON DELETE RESTRICT). Each changed dish gets a new version and updated_at, so a client
     * holding the old version is told the dish changed (409) instead of silently overwriting this change.
     *
     * @return the number of dishes changed
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Dish d set d.categoryId = null, d.version = d.version + 1, d.updatedAt = :now"
            + " where d.categoryId = :categoryId")
    int clearCategory(@Param("categoryId") UUID categoryId, @Param("now") Instant now);
}
