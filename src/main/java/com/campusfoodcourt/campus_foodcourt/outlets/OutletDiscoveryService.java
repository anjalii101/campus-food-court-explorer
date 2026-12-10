package com.campusfoodcourt.campus_foodcourt.outlets;

import com.campusfoodcourt.campus_foodcourt.common.PageResponse;
import com.campusfoodcourt.campus_foodcourt.exception.ResourceNotFoundException;
import com.campusfoodcourt.campus_foodcourt.outlets.dto.PublicOutletResponse;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Public, unauthenticated outlet discovery. Lists only outlets that are ACTIVE <b>and</b> whose owner's account is
 * ACTIVE. Any other outlet (suspended, or owned by a suspended/deactivated vendor) is indistinguishable from one that
 * does not exist: it is not listed, and looking it up returns the same 404 as an unknown id.
 */
@Service
public class OutletDiscoveryService {

    private final OutletRepository outlets;
    private final Clock clock;

    public OutletDiscoveryService(OutletRepository outlets, Clock clock) {
        this.outlets = outlets;
        this.clock = clock;
    }

    /** Sorted by name (ignoring case), then id, so pages are stable. */
    @Transactional(readOnly = true)
    public PageResponse<PublicOutletResponse> list(int page, int size) {
        Instant now = clock.instant(); // one instant for the whole page, so every openNow is computed consistently
        return PageResponse.of(outlets.findPubliclyVisible(PageRequest.of(page, size)),
                o -> PublicOutletResponse.from(o, now));
    }

    @Transactional(readOnly = true)
    public PublicOutletResponse get(UUID outletId) {
        return outlets.findPubliclyVisibleById(outletId)
                .map(o -> PublicOutletResponse.from(o, clock.instant()))
                .orElseThrow(() -> new ResourceNotFoundException("Outlet not found"));
    }
}
