package com.campusfoodcourt.campus_foodcourt.menu.dto;

import com.campusfoodcourt.campus_foodcourt.menu.DietaryType;
import com.campusfoodcourt.campus_foodcourt.menu.Dish;

import java.util.UUID;

/**
 * What anyone, signed in or not, may see about a dish. Built field by field (an allow-list), so a new entity field never
 * leaks by accident. It deliberately contains no stock quantity, no separate on/off switch, no version, no timestamps,
 * no image reference and nothing about the owner.
 *
 * @param available    the dish can currently be ordered: switched on and not sold out (see
 *                     {@link Dish#isAvailableForOrdering()}); the exact stock stays private
 * @param categoryName {@code null} for an uncategorised dish
 */
public record PublicDishResponse(
        UUID id,
        UUID outletId,
        String outletName,
        UUID categoryId,
        String categoryName,
        String name,
        String description,
        long pricePaise,
        DietaryType dietaryType,
        boolean available) {

    /** {@code categoryName} is resolved by the caller, so a page of dishes needs one category query, not one per dish. */
    public static PublicDishResponse from(Dish d, String categoryName) {
        return new PublicDishResponse(d.getId(), d.getOutlet().getId(), d.getOutlet().getName(), d.getCategoryId(),
                categoryName, d.getName(), d.getDescription(), d.getPricePaise(), d.getDietaryType(),
                d.isAvailableForOrdering());
    }
}
