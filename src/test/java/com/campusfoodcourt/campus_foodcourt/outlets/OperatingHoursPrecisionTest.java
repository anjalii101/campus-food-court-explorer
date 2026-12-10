package com.campusfoodcourt.campus_foodcourt.outlets;

import com.campusfoodcourt.campus_foodcourt.support.AbstractVendorApiTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Audit item F4, against the embedded PostgreSQL: opening and closing times finer than what is stored.
 * <p>
 * Reproduced before the fix: TIME values are written at millisecond precision, so
 * <ul>
 *   <li>{@code 10:00:00.0000001-10:00:00.0000002} passed validation but was stored as {@code 10:00:00-10:00:00}, which
 *       violates ck_outlet_operating_hours_closes_after_opens: HTTP 500;</li>
 *   <li>{@code 09:00:00.123456789} (and {@code 09:00:00.123456}) was stored as {@code 09:00:00.123}, while the PUT
 *       response echoed the unrounded value: the response differed from a later GET.</li>
 * </ul>
 * Fractions of a second are now rejected with 400; whole seconds are stored and returned exactly.
 */
class OperatingHoursPrecisionTest extends AbstractVendorApiTest {

    private static final String HOURS = "/api/v1/vendor/outlet/hours";

    @ParameterizedTest
    @CsvSource({
            "10:00:00.0000001, 10:00:00.0000002",  // collapsed into an empty interval (was a 500)
            "09:00:00.123456789, 17:00",           // rounded on save (response differed from the stored value)
            "09:00:00.123456, 17:00",              // microseconds: still rounded to milliseconds
            "09:00:00.5, 17:00",
            "09:00, 17:00:00.999"})
    void fractionsOfASecondAreRejectedAndNothingIsWritten(String opensAt, String closesAt) throws Exception {
        Vendor vendor = newVendor(newAdmin());
        putAs(vendor.account(), HOURS, Map.of("version", 0, "hours", List.of(day(1, opensAt, closesAt))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['hours[0].wholeSeconds']").exists());

        assertThat(outletVersion(vendor.outletId())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from outlet_operating_hours where outlet_id = ?",
                Integer.class, vendor.outletId())).isZero();
    }

    @ParameterizedTest
    @CsvSource({"09:00, 17:30, 09:00:00, 17:30:00", "09:00:30, 09:00:31, 09:00:30, 09:00:31"})
    void wholeSecondsAreStoredAndReturnedExactly(String opensAt, String closesAt, String storedOpens,
                                                 String storedCloses) throws Exception {
        Vendor vendor = newVendor(newAdmin());
        JsonNode saved = body(putAs(vendor.account(), HOURS, Map.of("version", 0, "hours",
                List.of(day(1, opensAt, closesAt)))).andExpect(status().isOk()).andReturn()).path("hours");
        JsonNode read = body(getAs(vendor.account(), HOURS).andExpect(status().isOk()).andReturn()).path("hours");

        assertThat(saved).as("PUT response vs. a later GET").isEqualTo(read);
        assertThat(jdbc.queryForMap("select opens_at::text as opens, closes_at::text as closes"
                + " from outlet_operating_hours where outlet_id = ?", vendor.outletId()))
                .containsEntry("opens", storedOpens).containsEntry("closes", storedCloses);
    }

    private static Map<String, Object> day(int dayOfWeek, String opensAt, String closesAt) {
        return Map.of("dayOfWeek", dayOfWeek, "opensAt", opensAt, "closesAt", closesAt);
    }
}
