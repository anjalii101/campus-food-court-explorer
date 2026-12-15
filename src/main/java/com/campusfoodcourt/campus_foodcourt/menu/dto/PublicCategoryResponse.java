package com.campusfoodcourt.campus_foodcourt.menu.dto;

import com.campusfoodcourt.campus_foodcourt.menu.MenuCategory;

import java.util.UUID;

/** A menu section as anyone may see it: no version, no timestamps, no owner. */
public record PublicCategoryResponse(UUID id, String name, int displayOrder) {

    public static PublicCategoryResponse from(MenuCategory c) {
        return new PublicCategoryResponse(c.getId(), c.getName(), c.getDisplayOrder());
    }
}
