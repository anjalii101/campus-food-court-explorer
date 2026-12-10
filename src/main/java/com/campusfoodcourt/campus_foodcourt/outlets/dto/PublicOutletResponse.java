package com.campusfoodcourt.campus_foodcourt.outlets.dto;

import com.campusfoodcourt.campus_foodcourt.outlets.Outlet;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What anyone, signed in or not, may see about an outlet. Built field by field from the entity (an allow-list), so a
 * new entity field never leaks by accident. It deliberately contains no owner information (no vendor user id, owner
 * name or account email), no administrative status, no version and no timestamps. The contact fields are the outlet's
 * business contact details as given by the vendor.
 *
 * @param manuallyClosed the vendor has temporarily closed the outlet regardless of its hours
 * @param openNow        open for customers right now (see {@link Outlet#isOpenAt})
 */
public record PublicOutletResponse(
        UUID id,
        String name,
        String description,
        String location,
        String contactPhone,
        String contactEmail,
        boolean manuallyClosed,
        boolean openNow,
        List<OperatingHoursResponse> operatingHours) {

    public static PublicOutletResponse from(Outlet o, Instant now) {
        return new PublicOutletResponse(o.getId(), o.getName(), o.getDescription(), o.getLocation(),
                o.getContactPhone(), o.getContactEmail(), o.isManuallyClosed(), o.isOpenAt(now),
                OperatingHoursResponse.listOf(o.getOperatingHours()));
    }
}
