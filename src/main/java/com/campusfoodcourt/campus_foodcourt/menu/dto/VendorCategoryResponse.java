package com.campusfoodcourt.campus_foodcourt.menu.dto;

import com.campusfoodcourt.campus_foodcourt.menu.MenuCategory;

import java.time.Instant;
import java.util.UUID;

/** A category as its vendor sees it, including the version needed for the next change. */
public record VendorCategoryResponse(
        UUID id,
        String name,
        int displayOrder,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    public static VendorCategoryResponse from(MenuCategory c) {
        return new VendorCategoryResponse(c.getId(), c.getName(), c.getDisplayOrder(), c.getVersion(),
                c.getCreatedAt(), c.getUpdatedAt());
    }
}
