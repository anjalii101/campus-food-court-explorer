package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.menu.dto.CreateCategoryRequest;
import com.campusfoodcourt.campus_foodcourt.menu.dto.UpdateCategoryRequest;
import com.campusfoodcourt.campus_foodcourt.menu.dto.VendorCategoryResponse;
import com.campusfoodcourt.campus_foodcourt.security.AccountUserDetails;
import jakarta.validation.Valid;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Menu categories of the vendor's own outlet (ROLE_VENDOR). The outlet is resolved from the authenticated principal;
 * no path or body carries an outlet id.
 */
@RestController
@RequestMapping("/api/v1/vendor/outlet/categories")
public class VendorMenuCategoryController {

    private final MenuCategoryService service;

    public VendorMenuCategoryController(MenuCategoryService service) {
        this.service = service;
    }

    @GetMapping
    public List<VendorCategoryResponse> list(@AuthenticationPrincipal AccountUserDetails principal) {
        return service.list(principal.userId());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public VendorCategoryResponse create(@AuthenticationPrincipal AccountUserDetails principal,
                                         @Valid @RequestBody CreateCategoryRequest request) {
        return service.create(principal.userId(), request);
    }

    @PutMapping("/{categoryId}")
    public VendorCategoryResponse update(@AuthenticationPrincipal AccountUserDetails principal,
                                         @PathVariable UUID categoryId,
                                         @Valid @RequestBody UpdateCategoryRequest request) {
        return service.update(principal.userId(), categoryId, request);
    }

    /** Its dishes become uncategorised. {@code version} is the category's current version. */
    @DeleteMapping("/{categoryId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal AccountUserDetails principal, @PathVariable UUID categoryId,
                       @RequestParam @PositiveOrZero long version) {
        service.delete(principal.userId(), categoryId, version);
    }
}
