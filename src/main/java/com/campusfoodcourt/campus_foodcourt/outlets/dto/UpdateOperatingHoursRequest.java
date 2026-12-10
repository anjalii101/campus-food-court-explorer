package com.campusfoodcourt.campus_foodcourt.outlets.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.time.LocalTime;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Replaces the whole weekly schedule. Rules (unchanged from the outlets schema, V4):
 * <ul>
 *   <li>at most one interval per ISO weekday (Monday = 1 ... Sunday = 7);</li>
 *   <li>a weekday that is not listed is closed;</li>
 *   <li>times are Asia/Kolkata wall-clock times and {@code closesAt} must be after {@code opensAt} on the same day:
 *       no overnight intervals and no split shifts;</li>
 *   <li>times are whole seconds (no fractions of a second), so they are stored exactly.</li>
 * </ul>
 * An empty list closes the outlet on every day.
 */
public record UpdateOperatingHoursRequest(
        @NotNull @PositiveOrZero Long version,
        @NotNull @Size(max = 7) List<@NotNull @Valid Day> hours) {

    public record Day(
            @NotNull @Min(1) @Max(7) Integer dayOfWeek,
            @NotNull LocalTime opensAt,
            @NotNull LocalTime closesAt) {

        @JsonIgnore
        @AssertTrue(message = "closesAt must be after opensAt on the same day (overnight hours are not supported)")
        public boolean isClosingAfterOpening() {
            return opensAt == null || closesAt == null || closesAt.isAfter(opensAt);
        }

        /**
         * Times are stored with less than nanosecond precision (TIME columns are written at millisecond precision), so
         * a fraction of a second could be rounded on save: two different times could collapse into one (breaking the
         * closing-after-opening rule in the database) and the response would differ from what was stored. Whole
         * seconds are stored exactly.
         */
        @JsonIgnore
        @AssertTrue(message = "opensAt and closesAt must not contain fractions of a second")
        public boolean isWholeSeconds() {
            return (opensAt == null || opensAt.getNano() == 0) && (closesAt == null || closesAt.getNano() == 0);
        }
    }

    @JsonIgnore
    @AssertTrue(message = "each dayOfWeek may appear at most once")
    public boolean isOneIntervalPerDay() {
        if (hours == null) {
            return true;
        }
        Set<Integer> seen = new HashSet<>();
        return hours.stream().filter(Objects::nonNull).map(Day::dayOfWeek).filter(Objects::nonNull)
                .allMatch(seen::add);
    }
}
