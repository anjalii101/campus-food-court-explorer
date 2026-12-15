package com.campusfoodcourt.campus_foodcourt.menu.dto;

import com.campusfoodcourt.campus_foodcourt.menu.Dish;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

/**
 * Sets the vendor's stock count. This is the vendor's own count of units on hand; reserving and deducting stock for
 * orders belongs to the ordering milestones.
 *
 * @param stockQuantity 0 to {@value Dish#MAX_STOCK_QUANTITY}, or {@code null} (or omitted) to stop tracking stock
 */
public record DishStockRequest(
        @NotNull @PositiveOrZero Long version,
        @Min(0) @Max(Dish.MAX_STOCK_QUANTITY) Integer stockQuantity) {
}
