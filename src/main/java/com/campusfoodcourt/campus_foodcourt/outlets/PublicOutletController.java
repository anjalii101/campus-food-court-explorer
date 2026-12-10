package com.campusfoodcourt.campus_foodcourt.outlets;

import com.campusfoodcourt.campus_foodcourt.common.PageResponse;
import com.campusfoodcourt.campus_foodcourt.outlets.dto.PublicOutletResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Public outlet discovery; no authentication required (SecurityConfig). */
@RestController
@RequestMapping("/api/v1/outlets")
public class PublicOutletController {

    private final OutletDiscoveryService discovery;

    public PublicOutletController(OutletDiscoveryService discovery) {
        this.discovery = discovery;
    }

    /** Visible outlets sorted by name; {@code size} is 1-50 (larger values are rejected with 400). */
    @GetMapping
    public PageResponse<PublicOutletResponse> list(
            @RequestParam(defaultValue = "0") @Min(0) @Max(PageResponse.MAX_PAGE) int page,
            @RequestParam(defaultValue = PageResponse.DEFAULT_SIZE) @Min(1) @Max(PageResponse.MAX_SIZE) int size) {
        return discovery.list(page, size);
    }

    /** 404 both for unknown outlets and for outlets that are not publicly visible. */
    @GetMapping("/{id}")
    public PublicOutletResponse get(@PathVariable UUID id) {
        return discovery.get(id);
    }
}
