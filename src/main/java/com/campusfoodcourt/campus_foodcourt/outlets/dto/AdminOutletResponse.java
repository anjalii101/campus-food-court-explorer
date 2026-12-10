package com.campusfoodcourt.campus_foodcourt.outlets.dto;

import com.campusfoodcourt.campus_foodcourt.outlets.Outlet;
import com.campusfoodcourt.campus_foodcourt.outlets.OutletStatus;

import java.time.Instant;
import java.util.UUID;

/** An outlet as administrators manage it, including its owner and the {@code version} for suspend/reinstate. */
public record AdminOutletResponse(
        UUID id,
        Long vendorUserId,
        String name,
        String location,
        OutletStatus status,
        boolean manuallyClosed,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    public static AdminOutletResponse from(Outlet o) {
        return new AdminOutletResponse(o.getId(), o.getVendorUserId(), o.getName(), o.getLocation(), o.getStatus(),
                o.isManuallyClosed(), o.getVersion(), o.getCreatedAt(), o.getUpdatedAt());
    }
}
