package com.campusfoodcourt.campus_foodcourt.outlets;

import com.campusfoodcourt.campus_foodcourt.common.VersionRequest;
import com.campusfoodcourt.campus_foodcourt.outlets.dto.OperatingHoursView;
import com.campusfoodcourt.campus_foodcourt.outlets.dto.UpdateOperatingHoursRequest;
import com.campusfoodcourt.campus_foodcourt.outlets.dto.UpdateOutletDetailsRequest;
import com.campusfoodcourt.campus_foodcourt.outlets.dto.VendorOutletResponse;
import com.campusfoodcourt.campus_foodcourt.security.AccountUserDetails;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The vendor's own outlet (ROLE_VENDOR). "Own" is always resolved from the authenticated principal; there is no outlet
 * id in any of these paths, so a vendor cannot address another vendor's outlet.
 */
@RestController
@RequestMapping("/api/v1/vendor/outlet")
public class VendorOutletController {

    private final OutletService service;

    public VendorOutletController(OutletService service) {
        this.service = service;
    }

    @GetMapping
    public VendorOutletResponse get(@AuthenticationPrincipal AccountUserDetails principal) {
        return service.getOwn(principal.userId());
    }

    @PutMapping
    public VendorOutletResponse updateDetails(@AuthenticationPrincipal AccountUserDetails principal,
                                              @Valid @RequestBody UpdateOutletDetailsRequest request) {
        return service.updateOwnDetails(principal.userId(), request);
    }

    @GetMapping("/hours")
    public OperatingHoursView hours(@AuthenticationPrincipal AccountUserDetails principal) {
        return service.getOwnHours(principal.userId());
    }

    @PutMapping("/hours")
    public OperatingHoursView replaceHours(@AuthenticationPrincipal AccountUserDetails principal,
                                           @Valid @RequestBody UpdateOperatingHoursRequest request) {
        return service.replaceOwnHours(principal.userId(), request);
    }

    @PostMapping("/close")
    public VendorOutletResponse close(@AuthenticationPrincipal AccountUserDetails principal,
                                      @Valid @RequestBody VersionRequest request) {
        return service.closeOwn(principal.userId(), request.version());
    }

    @PostMapping("/reopen")
    public VendorOutletResponse reopen(@AuthenticationPrincipal AccountUserDetails principal,
                                       @Valid @RequestBody VersionRequest request) {
        return service.reopenOwn(principal.userId(), request.version());
    }
}
