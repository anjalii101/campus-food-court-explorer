package com.campusfoodcourt.campus_foodcourt.outlets.dto;

import com.campusfoodcourt.campus_foodcourt.outlets.Outlet;

import java.util.List;

/** The vendor's weekly schedule plus the outlet {@code version} to send back when replacing it. */
public record OperatingHoursView(long version, List<OperatingHoursResponse> hours) {

    public static OperatingHoursView from(Outlet o) {
        return new OperatingHoursView(o.getVersion(), OperatingHoursResponse.listOf(o.getOperatingHours()));
    }
}
