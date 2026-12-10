package com.campusfoodcourt.campus_foodcourt.vendors;

import com.campusfoodcourt.campus_foodcourt.security.AccountUserDetails;
import com.campusfoodcourt.campus_foodcourt.vendors.dto.VendorApplicationRequest;
import com.campusfoodcourt.campus_foodcourt.vendors.dto.VendorApplicationResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

/**
 * The applicant's side of vendor onboarding. The applicant is always the authenticated principal; no applicant id is
 * ever read from the request. There is no withdrawal endpoint.
 */
@RestController
@RequestMapping("/api/v1/vendor-applications")
public class VendorApplicationController {

    private final VendorApplicationService service;

    public VendorApplicationController(VendorApplicationService service) {
        this.service = service;
    }

    /** 201 with the new PENDING application; 403 if the stored role is not ROLE_USER; 409 if one is pending. */
    @PostMapping
    public ResponseEntity<VendorApplicationResponse> submit(@AuthenticationPrincipal AccountUserDetails principal,
                                                            @Valid @RequestBody VendorApplicationRequest request) {
        VendorApplicationResponse created = service.submit(principal.userId(), request);
        return ResponseEntity.created(URI.create("/api/v1/vendor-applications/me/" + created.id())).body(created);
    }

    /** The caller's applications, newest first (the full history, including rejected ones). */
    @GetMapping("/me")
    public List<VendorApplicationResponse> history(@AuthenticationPrincipal AccountUserDetails principal) {
        return service.history(principal.userId());
    }

    /** One of the caller's applications; 404 for an unknown id and for another user's application alike. */
    @GetMapping("/me/{id}")
    public VendorApplicationResponse one(@AuthenticationPrincipal AccountUserDetails principal,
                                         @PathVariable UUID id) {
        return service.ownApplication(principal.userId(), id);
    }
}
