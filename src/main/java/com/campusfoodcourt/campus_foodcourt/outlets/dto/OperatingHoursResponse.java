package com.campusfoodcourt.campus_foodcourt.outlets.dto;

import com.campusfoodcourt.campus_foodcourt.outlets.OperatingHours;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

/**
 * Opening interval of one weekday: ISO day number (Monday = 1 ... Sunday = 7), wall-clock times in Asia/Kolkata,
 * opening inclusive and closing exclusive. Days without an entry are closed.
 */
public record OperatingHoursResponse(int dayOfWeek, LocalTime opensAt, LocalTime closesAt) {

    /** Monday to Sunday; closed days are absent. */
    public static List<OperatingHoursResponse> listOf(Map<DayOfWeek, OperatingHours> hours) {
        return hours.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> new OperatingHoursResponse(e.getKey().getValue(), e.getValue().opensAt(),
                        e.getValue().closesAt()))
                .toList();
    }
}
