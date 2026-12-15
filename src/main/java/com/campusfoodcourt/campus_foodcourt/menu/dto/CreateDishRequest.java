package com.campusfoodcourt.campus_foodcourt.menu.dto;

import com.campusfoodcourt.campus_foodcourt.menu.DietaryType;
import com.campusfoodcourt.campus_foodcourt.menu.Dish;
import com.campusfoodcourt.campus_foodcourt.validation.InputText;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * Adds a dish to the vendor's own outlet. Only these fields are accepted: the outlet, ids, timestamps, the deleted flag
 * and the image reference are never taken from the client. Leading and trailing Unicode whitespace is removed before
 * validation ({@link InputText#strip}); a blank description is stored as NULL.
 *
 * @param pricePaise    exact price in paise (Rs 1 = 100 paise), 1 to {@value Dish#MAX_PRICE_PAISE}; a JSON number
 *                      with a fraction is rejected, never rounded
 * @param categoryId    a category of the same outlet, or omitted for an uncategorised dish
 * @param available     omitted means available
 * @param stockQuantity omitted means stock is not tracked; 0 means tracked and sold out
 */
public record CreateDishRequest(
        @NotBlank @Size(max = Dish.MAX_NAME_LENGTH) String name,
        @Size(max = Dish.MAX_DESCRIPTION_LENGTH) String description,
        @NotNull @Min(1) @Max(Dish.MAX_PRICE_PAISE) Long pricePaise,
        @NotNull DietaryType dietaryType,
        UUID categoryId,
        Boolean available,
        @Min(0) @Max(Dish.MAX_STOCK_QUANTITY) Integer stockQuantity) {

    public CreateDishRequest {
        name = InputText.strip(name);
        description = InputText.strip(description);
    }
}
