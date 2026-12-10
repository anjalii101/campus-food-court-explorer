package com.campusfoodcourt.campus_foodcourt.outlets.dto;

import com.campusfoodcourt.campus_foodcourt.outlets.Outlet;
import com.campusfoodcourt.campus_foodcourt.outlets.OutletStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The vendor's view of their own outlet. Includes the administrative {@code status} (read-only for the vendor) and the
 * {@code version} to send back with every change.
 */
public record VendorOutletResponse(
        UUID id,
        String name,
        String description,
        String location,
        String contactPhone,
        String contactEmail,
        OutletStatus status,
        boolean manuallyClosed,
        boolean openNow,
        List<OperatingHoursResponse> operatingHours,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    public static VendorOutletResponse from(Outlet o, Instant now) {
        return new VendorOutletResponse(o.getId(), o.getName(), o.getDescription(), o.getLocation(),
                o.getContactPhone(), o.getContactEmail(), o.getStatus(), o.isManuallyClosed(), o.isOpenAt(now),
                OperatingHoursResponse.listOf(o.getOperatingHours()), o.getVersion(), o.getCreatedAt(),
                o.getUpdatedAt());
    }
}
