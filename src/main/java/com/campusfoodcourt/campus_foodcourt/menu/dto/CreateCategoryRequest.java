package com.campusfoodcourt.campus_foodcourt.menu.dto;

import com.campusfoodcourt.campus_foodcourt.menu.MenuCategory;
import com.campusfoodcourt.campus_foodcourt.validation.InputText;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Creates a menu category of the vendor's own outlet. The outlet is never taken from the client. Leading and trailing
 * Unicode whitespace is removed before validation ({@link InputText#strip}).
 *
 * @param displayOrder 0-1000, lower first; omitted means 0
 */
public record CreateCategoryRequest(
        @NotBlank @Size(max = MenuCategory.MAX_NAME_LENGTH) String name,
        @Min(0) @Max(MenuCategory.MAX_DISPLAY_ORDER) Integer displayOrder) {

    public CreateCategoryRequest {
        name = InputText.strip(name);
    }

    public int displayOrderOrDefault() {
        return displayOrder == null ? 0 : displayOrder;
    }
}
