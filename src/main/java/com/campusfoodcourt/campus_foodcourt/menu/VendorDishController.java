package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.common.PageResponse;
import com.campusfoodcourt.campus_foodcourt.menu.dto.CreateDishRequest;
import com.campusfoodcourt.campus_foodcourt.menu.dto.DishAvailabilityRequest;
import com.campusfoodcourt.campus_foodcourt.menu.dto.DishSearchParameters;
import com.campusfoodcourt.campus_foodcourt.menu.dto.DishStockRequest;
import com.campusfoodcourt.campus_foodcourt.menu.dto.UpdateDishRequest;
import com.campusfoodcourt.campus_foodcourt.menu.dto.VendorDishResponse;
import com.campusfoodcourt.campus_foodcourt.security.AccountUserDetails;
import com.campusfoodcourt.campus_foodcourt.validation.InputText;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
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

import java.util.UUID;

/**
 * Dishes of the vendor's own outlet (ROLE_VENDOR). The outlet is resolved from the authenticated principal; a dish id
 * of another outlet is answered like an unknown one (404).
 */
@RestController
@RequestMapping("/api/v1/vendor/outlet/dishes")
public class VendorDishController {

    private final DishService service;

    public VendorDishController(DishService service) {
        this.service = service;
    }

    /** Current dishes (deleted ones excluded); {@code available} filters on what students can order. */
    @GetMapping
    public PageResponse<VendorDishResponse> list(
            @AuthenticationPrincipal AccountUserDetails principal,
            @RequestParam(required = false) @Size(max = DishSearchParameters.MAX_QUERY_LENGTH) String q,
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) Boolean available,
            @RequestParam(required = false) DishSort sort,
            @RequestParam(defaultValue = "0") @Min(0) @Max(PageResponse.MAX_PAGE) int page,
            @RequestParam(defaultValue = PageResponse.DEFAULT_SIZE) @Min(1) @Max(PageResponse.MAX_SIZE) int size) {
        String text = InputText.strip(q);
        return service.list(principal.userId(), text == null || text.isEmpty() ? null : text, categoryId, available,
                sort, page, size);
    }

    @GetMapping("/{dishId}")
    public VendorDishResponse get(@AuthenticationPrincipal AccountUserDetails principal, @PathVariable UUID dishId) {
        return service.get(principal.userId(), dishId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public VendorDishResponse create(@AuthenticationPrincipal AccountUserDetails principal,
                                     @Valid @RequestBody CreateDishRequest request) {
        return service.create(principal.userId(), request);
    }

    @PutMapping("/{dishId}")
    public VendorDishResponse update(@AuthenticationPrincipal AccountUserDetails principal, @PathVariable UUID dishId,
                                     @Valid @RequestBody UpdateDishRequest request) {
        return service.update(principal.userId(), dishId, request);
    }

    @PutMapping("/{dishId}/availability")
    public VendorDishResponse setAvailability(@AuthenticationPrincipal AccountUserDetails principal,
                                              @PathVariable UUID dishId,
                                              @Valid @RequestBody DishAvailabilityRequest request) {
        return service.setAvailability(principal.userId(), dishId, request);
    }

    @PutMapping("/{dishId}/stock")
    public VendorDishResponse setStock(@AuthenticationPrincipal AccountUserDetails principal,
                                       @PathVariable UUID dishId, @Valid @RequestBody DishStockRequest request) {
        return service.setStock(principal.userId(), dishId, request);
    }

    /** Soft deletion. {@code version} is the dish's current version. */
    @DeleteMapping("/{dishId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal AccountUserDetails principal, @PathVariable UUID dishId,
                       @RequestParam @PositiveOrZero long version) {
        service.delete(principal.userId(), dishId, version);
    }
}
