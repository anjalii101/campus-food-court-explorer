package com.campusfoodcourt.campus_foodcourt.menu.dto;

import com.campusfoodcourt.campus_foodcourt.menu.DietaryType;
import com.campusfoodcourt.campus_foodcourt.menu.Dish;
import com.campusfoodcourt.campus_foodcourt.validation.InputText;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * Replaces a dish's details (PUT semantics: an omitted description or category is cleared). Availability and stock
 * are deliberately not part of this request; they have their own endpoints, so editing a description never interferes
 * with stock levels.
 */
public record UpdateDishRequest(
        @NotNull @PositiveOrZero Long version,
        @NotBlank @Size(max = Dish.MAX_NAME_LENGTH) String name,
        @Size(max = Dish.MAX_DESCRIPTION_LENGTH) String description,
        @NotNull @Min(1) @Max(Dish.MAX_PRICE_PAISE) Long pricePaise,
        @NotNull DietaryType dietaryType,
        UUID categoryId) {

    public UpdateDishRequest {
        name = InputText.strip(name);
        description = InputText.strip(description);
    }
}
