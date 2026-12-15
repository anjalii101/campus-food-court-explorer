package com.campusfoodcourt.campus_foodcourt.menu.dto;

import com.campusfoodcourt.campus_foodcourt.menu.MenuCategory;
import com.campusfoodcourt.campus_foodcourt.validation.InputText;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** Replaces a category's name and display order (PUT semantics: both are required). */
public record UpdateCategoryRequest(
        @NotNull @PositiveOrZero Long version,
        @NotBlank @Size(max = MenuCategory.MAX_NAME_LENGTH) String name,
        @NotNull @Min(0) @Max(MenuCategory.MAX_DISPLAY_ORDER) Integer displayOrder) {

    public UpdateCategoryRequest {
        name = InputText.strip(name);
    }
}
