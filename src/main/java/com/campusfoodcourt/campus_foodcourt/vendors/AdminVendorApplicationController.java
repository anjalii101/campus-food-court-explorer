package com.campusfoodcourt.campus_foodcourt.vendors;

import com.campusfoodcourt.campus_foodcourt.common.PageResponse;
import com.campusfoodcourt.campus_foodcourt.common.VersionRequest;
import com.campusfoodcourt.campus_foodcourt.security.AccountUserDetails;
import com.campusfoodcourt.campus_foodcourt.vendors.dto.AdminVendorApplicationResponse;
import com.campusfoodcourt.campus_foodcourt.vendors.dto.RejectVendorApplicationRequest;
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

/** Administrative review of vendor applications (ROLE_ADMIN; enforced by SecurityConfig and by the service). */
@RestController
@RequestMapping("/api/v1/admin/vendor-applications")
public class AdminVendorApplicationController {

    private final VendorApplicationService service;

    public AdminVendorApplicationController(VendorApplicationService service) {
        this.service = service;
    }

    /** The review queue, oldest first; {@code status} filters it (e.g. {@code ?status=PENDING}). */
    @GetMapping
    public PageResponse<AdminVendorApplicationResponse> list(
            @RequestParam(required = false) VendorApplicationStatus status,
            @RequestParam(defaultValue = "0") @Min(0) @Max(PageResponse.MAX_PAGE) int page,
            @RequestParam(defaultValue = PageResponse.DEFAULT_SIZE) @Min(1) @Max(PageResponse.MAX_SIZE) int size) {
        return service.list(status, page, size);
    }

    @GetMapping("/{id}")
    public AdminVendorApplicationResponse get(@PathVariable UUID id) {
        return service.get(id);
    }

    /** Body: {@code {"version": n}}, the version the administrator reviewed. 409 if stale or not approvable. */
    @PostMapping("/{id}/approve")
    public AdminVendorApplicationResponse approve(@AuthenticationPrincipal AccountUserDetails principal,
                                                  @PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return service.approve(principal.userId(), id, request.version());
    }

    /** Body: {@code {"version": n, "reason": "..."}}. The reason is shown to the applicant. */
    @PostMapping("/{id}/reject")
    public AdminVendorApplicationResponse reject(@AuthenticationPrincipal AccountUserDetails principal,
                                                 @PathVariable UUID id,
                                                 @Valid @RequestBody RejectVendorApplicationRequest request) {
        return service.reject(principal.userId(), id, request.version(), request.reason());
    }
}
