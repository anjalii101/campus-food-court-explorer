package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.common.PageResponse;
import com.campusfoodcourt.campus_foodcourt.menu.dto.DishSearchParameters;
import com.campusfoodcourt.campus_foodcourt.menu.dto.PublicCategoryResponse;
import com.campusfoodcourt.campus_foodcourt.menu.dto.PublicDishResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Public menu browsing and dish search; no authentication required (SecurityConfig, approved decision D2). */
@RestController
@RequestMapping("/api/v1")
public class PublicMenuController {

    private final MenuBrowsingService browsing;

    public PublicMenuController(MenuBrowsingService browsing) {
        this.browsing = browsing;
    }

    /** 404 for an unknown outlet and for one that is not publicly visible. */
    @GetMapping("/outlets/{outletId}/categories")
    public List<PublicCategoryResponse> categories(@PathVariable UUID outletId) {
        return browsing.categories(outletId);
    }

    /** Filters are query parameters (see {@link DishSearchParameters}); invalid values are rejected with 400. */
    @GetMapping("/dishes")
    public PageResponse<PublicDishResponse> search(
            @Valid DishSearchParameters filters,
            @RequestParam(defaultValue = "0") @Min(0) @Max(PageResponse.MAX_PAGE) int page,
            @RequestParam(defaultValue = PageResponse.DEFAULT_SIZE) @Min(1) @Max(PageResponse.MAX_SIZE) int size) {
        return browsing.search(filters, page, size);
    }

    /** 404 for an unknown or deleted dish and for one whose outlet is not publicly visible. */
    @GetMapping("/dishes/{dishId}")
    public PublicDishResponse get(@PathVariable UUID dishId) {
        return browsing.get(dishId);
    }
}
