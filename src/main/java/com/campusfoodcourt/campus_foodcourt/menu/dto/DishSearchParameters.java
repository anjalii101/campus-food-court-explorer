package com.campusfoodcourt.campus_foodcourt.menu.dto;

import com.campusfoodcourt.campus_foodcourt.menu.DietaryType;
import com.campusfoodcourt.campus_foodcourt.menu.Dish;
import com.campusfoodcourt.campus_foodcourt.menu.DishSort;
import com.campusfoodcourt.campus_foodcourt.validation.InputText;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * Optional filters of the public dish search, bound from query parameters. Every filter narrows the result; omitted
 * filters do not apply. Paging ({@code page}, {@code size}) is separate, as in every list endpoint.
 *
 * @param q             case-insensitive text found in the name or description; blank means no text filter
 * @param available     {@code true}: only dishes that can be ordered now; {@code false}: only those that cannot
 * @param minPricePaise inclusive lower bound
 * @param maxPricePaise inclusive upper bound; must not be below {@code minPricePaise}
 * @param sort          omitted means {@link DishSort#NAME}
 */
public record DishSearchParameters(
        UUID outletId,
        UUID categoryId,
        @Size(max = MAX_QUERY_LENGTH) String q,
        DietaryType dietaryType,
        Boolean available,
        @Min(0) @Max(Dish.MAX_PRICE_PAISE) Long minPricePaise,
        @Min(0) @Max(Dish.MAX_PRICE_PAISE) Long maxPricePaise,
        DishSort sort) {

    public static final int MAX_QUERY_LENGTH = 100;

    public DishSearchParameters {
        q = InputText.strip(q);
        if (q != null && q.isEmpty()) {
            q = null;
        }
    }

    /** Reported as a field error named {@code priceRange} when violated. */
    @AssertTrue(message = "minPricePaise must not be greater than maxPricePaise")
    public boolean isPriceRange() {
        return minPricePaise == null || maxPricePaise == null || minPricePaise <= maxPricePaise;
    }

    public DishSort sortOrDefault() {
        return sort == null ? DishSort.NAME : sort;
    }
}
