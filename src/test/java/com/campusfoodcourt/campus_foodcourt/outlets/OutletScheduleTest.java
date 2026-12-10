package com.campusfoodcourt.campus_foodcourt.outlets;

import com.campusfoodcourt.campus_foodcourt.support.MutableClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link Outlet#isOpenAt} and {@link Outlet#replaceOperatingHours} as plain unit tests (no database). */
class OutletScheduleTest {

    /** Monday 2026-01-05 00:00 in Asia/Kolkata. */
    private static final Instant MONDAY_MIDNIGHT_IST = Instant.parse("2026-01-04T18:30:00Z");

    private final MutableClock clock = new MutableClock(MONDAY_MIDNIGHT_IST);

    private Outlet outletOpenMonday(String opens, String closes) {
        Outlet outlet = new Outlet(1L, "Schedule", "Gate", clock);
        outlet.setHours(DayOfWeek.MONDAY, new OperatingHours(LocalTime.parse(opens), LocalTime.parse(closes)), clock);
        return outlet;
    }

    @ParameterizedTest(name = "{0} -> open={1}")
    @CsvSource({
            "2026-01-05T03:29:59.999999Z, false", // 08:59:59.999999 IST
            "2026-01-05T03:30:00Z,        true",  // 09:00 IST: opening time is inclusive
            "2026-01-05T08:00:00Z,        true",  // 13:30 IST
            "2026-01-05T11:29:59.999999Z, true",  // just before 17:00 IST
            "2026-01-05T11:30:00Z,        false", // 17:00 IST: closing time is exclusive
            "2026-01-05T18:29:59Z,        false", // Monday 23:59:59 IST
            "2026-01-06T03:30:00Z,        false", // Tuesday 09:00 IST: no hours on Tuesday
    })
    void openOnlyWithinTheIntervalOfThatWeekdayInAsiaKolkata(String instant, boolean open) {
        assertThat(outletOpenMonday("09:00", "17:00").isOpenAt(Instant.parse(instant))).isEqualTo(open);
    }

    @Test
    void weekdayIsTakenFromIndianWallClockTimeNotUtc() {
        Outlet outlet = outletOpenMonday("00:00", "06:00");
        // Sunday 20:00 UTC is Monday 01:30 in India.
        assertThat(outlet.isOpenAt(Instant.parse("2026-01-04T20:00:00Z"))).isTrue();
        // Monday 01:30 UTC is Monday 07:00 in India, after closing.
        assertThat(outlet.isOpenAt(Instant.parse("2026-01-05T01:30:00Z"))).isFalse();
    }

    @Test
    void suspendedOrManuallyClosedOutletIsNeverOpen() {
        Instant monday10 = Instant.parse("2026-01-05T04:30:00Z");
        Outlet outlet = outletOpenMonday("09:00", "17:00");
        assertThat(outlet.isOpenAt(monday10)).isTrue();

        outlet.closeManually(clock);
        assertThat(outlet.isOpenAt(monday10)).isFalse();
        outlet.reopenManually(clock);
        outlet.suspend(clock);
        assertThat(outlet.isOpenAt(monday10)).isFalse();
        outlet.reinstate(clock);
        assertThat(outlet.isOpenAt(monday10)).isTrue();
    }

    @Test
    void outletWithoutHoursIsAlwaysClosed() {
        Outlet outlet = new Outlet(1L, "No hours", "Gate", clock);
        for (int hour = 0; hour < 24 * 7; hour++) {
            assertThat(outlet.isOpenAt(MONDAY_MIDNIGHT_IST.plusSeconds(hour * 3600L))).isFalse();
        }
    }

    @Test
    void replacingTheScheduleClosesUnlistedDaysAndKeepsUnchangedOnes() {
        Outlet outlet = outletOpenMonday("09:00", "17:00");
        OperatingHours monday = outlet.hoursOn(DayOfWeek.MONDAY).orElseThrow();
        outlet.setHours(DayOfWeek.FRIDAY, new OperatingHours(LocalTime.of(10, 0), LocalTime.of(12, 0)), clock);
        clock.advance(java.time.Duration.ofMinutes(5));

        outlet.replaceOperatingHours(Map.of(DayOfWeek.MONDAY, monday,
                DayOfWeek.WEDNESDAY, new OperatingHours(LocalTime.of(8, 0), LocalTime.of(9, 0))), clock);

        assertThat(outlet.getOperatingHours()).containsOnlyKeys(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY);
        assertThat(outlet.hoursOn(DayOfWeek.MONDAY)).containsSame(monday);
        assertThat(outlet.hoursOn(DayOfWeek.FRIDAY)).isEmpty();
        assertThat(outlet.getUpdatedAt()).isEqualTo(clock.instant());

        outlet.replaceOperatingHours(Map.of(), clock);
        assertThat(outlet.getOperatingHours()).isEmpty();
    }
}
