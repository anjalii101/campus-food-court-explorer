package com.campusfoodcourt.campus_foodcourt.menu.dto;

import com.campusfoodcourt.campus_foodcourt.menu.DietaryType;
import com.campusfoodcourt.campus_foodcourt.menu.Dish;

import java.time.Instant;
import java.util.UUID;

/**
 * A dish as its vendor sees it: the stored switch ({@code available}) and stock count, plus the availability students
 * see ({@code availableForOrdering}), so the vendor can tell "switched off" from "sold out".
 *
 * @param stockQuantity        {@code null} when stock is not tracked; 0 means tracked and sold out
 * @param availableForOrdering exactly what public responses call {@code available}
 */
public record VendorDishResponse(
        UUID id,
        UUID categoryId,
        String name,
        String description,
        long pricePaise,
        DietaryType dietaryType,
        boolean available,
        Integer stockQuantity,
        boolean availableForOrdering,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    public static VendorDishResponse from(Dish d) {
        return new VendorDishResponse(d.getId(), d.getCategoryId(), d.getName(), d.getDescription(),
                d.getPricePaise(), d.getDietaryType(), d.isAvailable(), d.getStockQuantity(),
                d.isAvailableForOrdering(), d.getVersion(), d.getCreatedAt(), d.getUpdatedAt());
    }
}
