package com.campusfoodcourt.campus_foodcourt.outlets;

import com.campusfoodcourt.campus_foodcourt.support.AbstractAuthApiTest;
import com.campusfoodcourt.campus_foodcourt.support.MutableClock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Public, unauthenticated outlet discovery: visibility rules, privacy of the response, pagination, sorting and the
 * computed {@code openNow} (with a controllable clock). Fixtures are written with SQL on the embedded test database.
 */
class PublicOutletApiTest extends AbstractAuthApiTest {

    /** Monday 2026-01-05, 10:00 in Asia/Kolkata (04:30 UTC). */
    private static final Instant MONDAY_10_IST = Instant.parse("2026-01-05T04:30:00Z");
    private static final MutableClock CLOCK = new MutableClock(MONDAY_10_IST);

    @TestBean
    private Clock clock;

    static Clock clock() {
        return CLOCK;
    }

    @BeforeEach
    void resetClock() {
        CLOCK.set(MONDAY_10_IST);
    }

    // ---------------------------------------------------------------- visibility

    @Test
    void activeOutletOfAnActiveOwnerIsVisibleWithoutAuthentication() throws Exception {
        UUID id = outlet(owner("ACTIVE"), unique("Visible"), "ACTIVE");

        mvc.perform(get("/api/v1/outlets/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()));
        assertThat(allVisibleIds()).contains(id.toString());
    }

    @Test
    void suspendedOutletsAndOutletsOfInactiveOwnersAreHiddenLikeUnknownOnes() throws Exception {
        UUID suspended = outlet(owner("ACTIVE"), unique("Suspended"), "SUSPENDED");
        UUID suspendedOwner = outlet(owner("SUSPENDED"), unique("Owner suspended"), "ACTIVE");
        UUID deactivatedOwner = outlet(owner("DEACTIVATED"), unique("Owner deactivated"), "ACTIVE");

        JsonNode unknown = problemWithoutInstance(mvc.perform(get("/api/v1/outlets/{id}", UUID.randomUUID()))
                .andExpect(status().isNotFound()).andReturn());
        for (UUID hidden : List.of(suspended, suspendedOwner, deactivatedOwner)) {
            JsonNode problem = problemWithoutInstance(mvc.perform(get("/api/v1/outlets/{id}", hidden))
                    .andExpect(status().isNotFound()).andReturn());
            assertThat(problem).as("hidden outlet indistinguishable from an unknown one").isEqualTo(unknown);
        }
        assertThat(allVisibleIds()).doesNotContain(suspended.toString(), suspendedOwner.toString(),
                deactivatedOwner.toString());
    }

    @Test
    void outletReappearsWhenItsOwnerIsReactivated() throws Exception {
        long owner = owner("SUSPENDED");
        UUID id = outlet(owner, unique("Comeback"), "ACTIVE");
        mvc.perform(get("/api/v1/outlets/{id}", id)).andExpect(status().isNotFound());

        jdbc.update("update users set account_status = 'ACTIVE' where id = ?", owner);
        mvc.perform(get("/api/v1/outlets/{id}", id)).andExpect(status().isOk());
    }

    @Test
    void publicEndpointsIgnoreAnInvalidBearerToken() throws Exception {
        UUID id = outlet(owner("ACTIVE"), unique("Token"), "ACTIVE");
        mvc.perform(get("/api/v1/outlets/{id}", id).header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
                .andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- privacy

    @Test
    void responseContainsOnlyPublicOutletFields() throws Exception {
        long owner = owner("ACTIVE");
        UUID id = outlet(owner, unique("Private"), "ACTIVE");
        jdbc.update("update outlets set description = 'Snacks', contact_phone = '+91 99999 00000',"
                + " contact_email = 'counter@outlet.test' where id = ?", id);
        hours(id, 1, "09:00", "17:00");

        JsonNode outlet = json(mvc.perform(get("/api/v1/outlets/{id}", id)).andExpect(status().isOk()).andReturn());
        assertThat(fieldNames(outlet)).containsExactlyInAnyOrder("id", "name", "description", "location",
                "contactPhone", "contactEmail", "manuallyClosed", "openNow", "operatingHours");
        assertThat(fieldNames(outlet.path("operatingHours").get(0)))
                .containsExactlyInAnyOrder("dayOfWeek", "opensAt", "closesAt");

        String ownerEmail = jdbc.queryForObject("select email from users where id = ?", String.class, owner);
        String raw = outlet.toString();
        assertThat(raw).doesNotContain(ownerEmail).doesNotContain("vendor").doesNotContain("Public Owner")
                .doesNotContain("not-a-real-hash").doesNotContain("version");

        JsonNode page = json(mvc.perform(get("/api/v1/outlets?size=50")).andExpect(status().isOk()).andReturn());
        assertThat(fieldNames(page)).containsExactlyInAnyOrder("items", "page", "size", "totalItems", "totalPages");
        page.path("items").forEach(item -> assertThat(fieldNames(item)).doesNotContain("vendorUserId", "status",
                "version", "createdAt", "updatedAt"));
    }

    // ---------------------------------------------------------------- pagination and sorting

    @Test
    void pageSizeIsLimitedToFifty() throws Exception {
        mvc.perform(get("/api/v1/outlets?size=50")).andExpect(status().isOk()).andExpect(jsonPath("$.size").value(50));
        mvc.perform(get("/api/v1/outlets?size=51")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/outlets?size=0")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/outlets?page=-1")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/outlets")).andExpect(status().isOk()).andExpect(jsonPath("$.size").value(20));
    }

    @Test
    void outletsAreSortedByNameIgnoringCaseAcrossPages() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        outlet(owner("ACTIVE"), "zz " + tag + " beta", "ACTIVE");
        outlet(owner("ACTIVE"), "ZZ " + tag + " Alpha", "ACTIVE");
        outlet(owner("ACTIVE"), "zz " + tag + " Gamma", "ACTIVE");

        List<String> names = new ArrayList<>();
        int page = 0;
        JsonNode body;
        do {
            body = json(mvc.perform(get("/api/v1/outlets?size=2&page=" + page++)).andExpect(status().isOk())
                    .andReturn());
            assertThat(body.path("items").size()).isLessThanOrEqualTo(2);
            body.path("items").forEach(item -> names.add(item.path("name").asText()));
        } while (page < body.path("totalPages").asInt());

        assertThat(names).hasSize(body.path("totalItems").asInt()).doesNotHaveDuplicates();
        // Case is ignored ("ZZ ... Alpha" sorts before "zz ... beta"). Only names sharing this test's tag are compared,
        // because the exact order of unrelated names depends on the database collation.
        List<String> tagged = names.stream().filter(n -> n.toLowerCase(Locale.ROOT).startsWith("zz " + tag)).toList();
        assertThat(tagged).containsExactly("ZZ " + tag + " Alpha", "zz " + tag + " beta", "zz " + tag + " Gamma");
    }

    // ---------------------------------------------------------------- openNow

    @Test
    void openNowFollowsTheHoursWithInclusiveOpeningAndExclusiveClosing() throws Exception {
        UUID id = outlet(owner("ACTIVE"), unique("Hours"), "ACTIVE");
        hours(id, 1, "09:00", "17:00"); // Monday

        assertOpenAt(id, "2026-01-05T03:29:59Z", false); // 08:59:59 IST
        assertOpenAt(id, "2026-01-05T03:30:00Z", true);  // 09:00:00 IST, opening is inclusive
        assertOpenAt(id, "2026-01-05T11:29:59Z", true);  // 16:59:59 IST
        assertOpenAt(id, "2026-01-05T11:30:00Z", false); // 17:00:00 IST, closing is exclusive
        assertOpenAt(id, "2026-01-06T04:30:00Z", false); // Tuesday 10:00 IST: no hours, closed
    }

    @Test
    void openNowUsesAsiaKolkataNotUtc() throws Exception {
        UUID id = outlet(owner("ACTIVE"), unique("Zone"), "ACTIVE");
        hours(id, 1, "01:00", "02:00"); // Monday 01:00-02:00 IST = Sunday 19:30-20:30 UTC

        assertOpenAt(id, "2026-01-04T19:45:00Z", true);  // Sunday in UTC, already Monday 01:15 in India
        assertOpenAt(id, "2026-01-05T01:30:00Z", false); // Monday 01:30 UTC = 07:00 IST
    }

    @Test
    void manuallyClosedOutletIsVisibleButNotOpen() throws Exception {
        UUID id = outlet(owner("ACTIVE"), unique("Closed"), "ACTIVE");
        hours(id, 1, "09:00", "17:00");
        jdbc.update("update outlets set manually_closed = true where id = ?", id);

        mvc.perform(get("/api/v1/outlets/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.manuallyClosed").value(true))
                .andExpect(jsonPath("$.openNow").value(false));
    }

    @Test
    void outletWithoutHoursIsClosed() throws Exception {
        UUID id = outlet(owner("ACTIVE"), unique("No hours"), "ACTIVE");
        mvc.perform(get("/api/v1/outlets/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.openNow").value(false))
                .andExpect(jsonPath("$.operatingHours").isEmpty());
    }

    // ---------------------------------------------------------------- helpers

    private void assertOpenAt(UUID id, String instant, boolean open) throws Exception {
        CLOCK.set(Instant.parse(instant));
        mvc.perform(get("/api/v1/outlets/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.openNow").value(open));
    }

    private List<String> allVisibleIds() throws Exception {
        List<String> ids = new ArrayList<>();
        int page = 0;
        JsonNode body;
        do {
            MvcResult result = mvc.perform(get("/api/v1/outlets?size=50&page=" + page++)).andExpect(status().isOk())
                    .andReturn();
            body = json(result);
            body.path("items").forEach(item -> ids.add(item.path("id").asText()));
        } while (page < body.path("totalPages").asInt());
        return ids;
    }

    private long owner(String accountStatus) {
        return jdbc.queryForObject("insert into users (name, email, password, role, account_status) values"
                        + " ('Public Owner', ?, 'not-a-real-hash', 'ROLE_VENDOR', ?) returning id", Long.class,
                "owner-" + UUID.randomUUID() + "@campus.test", accountStatus);
    }

    private UUID outlet(long owner, String name, String status) {
        return jdbc.queryForObject("insert into outlets (id, vendor_user_id, name, location, status, created_at,"
                + " updated_at) values (gen_random_uuid(), ?, ?, 'North Block', ?, now(), now()) returning id",
                UUID.class, owner, name, status);
    }

    private void hours(UUID outlet, int day, String opens, String closes) {
        jdbc.update("insert into outlet_operating_hours (outlet_id, day_of_week, opens_at, closes_at)"
                + " values (?, ?, ?::time, ?::time)", outlet, day, opens, closes);
    }

    /** The problem response minus "instance", which only echoes the requested path. */
    private JsonNode problemWithoutInstance(MvcResult result) throws Exception {
        ObjectNode problem =
                (ObjectNode) json(result);
        problem.remove("instance");
        return problem;
    }

    private static String unique(String prefix) {
        return prefix + " " + UUID.randomUUID().toString().substring(0, 8);
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
