package com.campusfoodcourt.campus_foodcourt.outlets;

import com.campusfoodcourt.campus_foodcourt.common.PageResponse;
import com.campusfoodcourt.campus_foodcourt.common.VersionRequest;
import com.campusfoodcourt.campus_foodcourt.outlets.dto.AdminOutletResponse;
import com.campusfoodcourt.campus_foodcourt.security.AccountUserDetails;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Administrative outlet management (ROLE_ADMIN). Suspension and reinstatement are audited. */
@RestController
@RequestMapping("/api/v1/admin/outlets")
public class AdminOutletController {

    private final OutletService service;

    public AdminOutletController(OutletService service) {
        this.service = service;
    }

    @GetMapping
    public PageResponse<AdminOutletResponse> list(
            @RequestParam(required = false) OutletStatus status,
            @RequestParam(defaultValue = "0") @Min(0) @Max(PageResponse.MAX_PAGE) int page,
            @RequestParam(defaultValue = PageResponse.DEFAULT_SIZE) @Min(1) @Max(PageResponse.MAX_SIZE) int size) {
        return service.list(status, page, size);
    }

    @PostMapping("/{id}/suspend")
    public AdminOutletResponse suspend(@AuthenticationPrincipal AccountUserDetails principal, @PathVariable UUID id,
                                       @Valid @RequestBody VersionRequest request) {
        return service.suspend(principal.userId(), id, request.version());
    }

    @PostMapping("/{id}/reinstate")
    public AdminOutletResponse reinstate(@AuthenticationPrincipal AccountUserDetails principal, @PathVariable UUID id,
                                         @Valid @RequestBody VersionRequest request) {
        return service.reinstate(principal.userId(), id, request.version());
    }
}
