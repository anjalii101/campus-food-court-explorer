package com.campusfoodcourt.campus_foodcourt.outlets;

import com.campusfoodcourt.campus_foodcourt.support.AbstractVendorApiTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A vendor managing their own outlet, and administrators suspending/reinstating outlets (audited). */
class OutletManagementApiTest extends AbstractVendorApiTest {

    private static final String OWN = "/api/v1/vendor/outlet";

    // ---------------------------------------------------------------- vendor: details

    @Test
    void vendorReadsOwnOutlet() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        getAs(vendor.account(), OWN).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(vendor.outletId().toString()))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.manuallyClosed").value(false))
                .andExpect(jsonPath("$.openNow").value(false)) // no hours yet
                .andExpect(jsonPath("$.operatingHours").isEmpty())
                .andExpect(jsonPath("$.version").value(0));
    }

    @Test
    void vendorUpdatesDetailsWithTheCurrentVersion() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        String newName = uniqueName("Renamed");
        Map<String, Object> body = details(0, "  " + newName + "  ");
        body.put("description", "  ");
        body.put("contactPhone", "080 1234-5678");

        putAs(vendor.account(), OWN, body).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(newName))
                .andExpect(jsonPath("$.description").doesNotExist())
                .andExpect(jsonPath("$.location").value("Main Gate"))
                .andExpect(jsonPath("$.contactPhone").value("080 1234-5678"))
                .andExpect(jsonPath("$.contactEmail").doesNotExist())
                .andExpect(jsonPath("$.version").value(1));

        // The same version again is stale now.
        putAs(vendor.account(), OWN, details(0, uniqueName("Lost update"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_VERSION"));
        assertThat(jdbc.queryForObject("select name from outlets where id = ?", String.class, vendor.outletId()))
                .isEqualTo(newName);
    }

    @Test
    void vendorCannotChangeAdministrativeOrInternalFields() throws Exception {
        Account admin = newAdmin();
        Vendor vendor = newVendor(admin);
        Vendor other = newVendor(admin);
        Map<String, Object> body = details(0, uniqueName("Sneaky"));
        body.put("status", "SUSPENDED");
        body.put("vendorUserId", other.id());
        body.put("id", other.outletId().toString());
        body.put("manuallyClosed", true);
        body.put("createdAt", "2000-01-01T00:00:00Z");

        putAs(vendor.account(), OWN, body).andExpect(status().isOk());

        Map<String, Object> row = jdbc.queryForMap("select vendor_user_id, status, manually_closed from outlets"
                + " where id = ?", vendor.outletId());
        assertThat(row).containsEntry("vendor_user_id", vendor.id()).containsEntry("status", "ACTIVE")
                .containsEntry("manually_closed", false);
        assertThat(outletVersion(other.outletId())).as("the other vendor's outlet is untouched").isZero();
    }

    @Test
    void outletNamesStayUniqueIgnoringCase() throws Exception {
        Account admin = newAdmin();
        String taken = uniqueName("Taken");
        newVendor(admin, taken);
        Vendor vendor = newVendor(admin);

        putAs(vendor.account(), OWN, details(0, taken.toLowerCase())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OUTLET_NAME_TAKEN"));
        assertThat(outletVersion(vendor.outletId())).isZero();
    }

    @Test
    void invalidDetailsAreRejected() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        Map<String, Object> body = details(0, " ");
        body.put("location", null);
        body.put("contactEmail", "nope");
        body.put("version", -1);
        putAs(vendor.account(), OWN, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.name").exists())
                .andExpect(jsonPath("$.errors.location").exists())
                .andExpect(jsonPath("$.errors.contactEmail").exists())
                .andExpect(jsonPath("$.errors.version").exists());
        Map<String, Object> noVersion = details(0, uniqueName("No version"));
        noVersion.remove("version");
        putAs(vendor.account(), OWN, noVersion).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.version").exists());
    }

    // ---------------------------------------------------------------- vendor: ownership and access

    @Test
    void eachVendorOnlyEverSeesAndChangesTheirOwnOutlet() throws Exception {
        Account admin = newAdmin();
        Vendor alice = newVendor(admin);
        Vendor bob = newVendor(admin);

        getAs(alice.account(), OWN).andExpect(jsonPath("$.id").value(alice.outletId().toString()));
        getAs(bob.account(), OWN).andExpect(jsonPath("$.id").value(bob.outletId().toString()));

        putAs(alice.account(), OWN, details(0, uniqueName("Alice"))).andExpect(status().isOk());
        postAs(alice.account(), OWN + "/close", Map.of("version", 1)).andExpect(status().isOk());

        assertThat(outletVersion(bob.outletId())).isZero();
        assertThat(jdbc.queryForObject("select manually_closed from outlets where id = ?", Boolean.class,
                bob.outletId())).isFalse();
    }

    @Test
    void onlyVendorsCanUseTheVendorEndpoints() throws Exception {
        Account student = newStudent();
        Account admin = newAdmin();
        for (Account account : List.of(student, admin)) {
            getAs(account, OWN).andExpect(status().isForbidden());
            putAs(account, OWN, details(0, uniqueName("Nope"))).andExpect(status().isForbidden());
            putAs(account, OWN + "/hours", Map.of("version", 0, "hours", List.of())).andExpect(status().isForbidden());
            postAs(account, OWN + "/close", Map.of("version", 0)).andExpect(status().isForbidden());
        }
        mvc.perform(get(OWN)).andExpect(status().isUnauthorized());
    }

    // ---------------------------------------------------------------- vendor: operating hours

    @Test
    void vendorReplacesTheWeeklyScheduleAndMissingDaysAreClosed() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        List<Map<String, Object>> week = List.of(day(3, "10:00", "18:00"), day(1, "09:00", "17:30"),
                day(7, "11:00", "15:00"));

        JsonNode saved = body(putAs(vendor.account(), OWN + "/hours", Map.of("version", 0, "hours", week))
                .andExpect(status().isOk()).andReturn());
        assertThat(saved.path("version").asLong()).isEqualTo(1);
        assertThat(saved.path("hours")).extracting(h -> h.path("dayOfWeek").asInt()).containsExactly(1, 3, 7);
        assertThat(saved.path("hours").get(0).path("opensAt").asText()).startsWith("09:00");
        assertThat(saved.path("hours").get(0).path("closesAt").asText()).startsWith("17:30");

        // Replace: Wednesday and Sunday disappear (closed), Monday changes.
        putAs(vendor.account(), OWN + "/hours", Map.of("version", 1, "hours", List.of(day(1, "08:00", "12:00"))))
                .andExpect(status().isOk());
        JsonNode read = body(getAs(vendor.account(), OWN + "/hours").andExpect(status().isOk()).andReturn());
        assertThat(read.path("hours")).hasSize(1);
        assertThat(read.path("hours").get(0).path("dayOfWeek").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForList("select day_of_week from outlet_operating_hours where outlet_id = ?",
                Integer.class, vendor.outletId())).containsExactly(1);

        // An empty list closes every day.
        putAs(vendor.account(), OWN + "/hours", Map.of("version", 2, "hours", List.of())).andExpect(status().isOk())
                .andExpect(jsonPath("$.hours").isEmpty());
    }

    @Test
    void invalidSchedulesAreRejected() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        String hours = OWN + "/hours";

        putAs(vendor.account(), hours, Map.of("version", 0, "hours",
                List.of(day(1, "09:00", "12:00"), day(1, "14:00", "18:00"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.oneIntervalPerDay").exists());
        putAs(vendor.account(), hours, Map.of("version", 0, "hours", List.of(day(2, "18:00", "09:00"))))
                .andExpect(status().isBadRequest()); // overnight
        putAs(vendor.account(), hours, Map.of("version", 0, "hours", List.of(day(2, "09:00", "09:00"))))
                .andExpect(status().isBadRequest()); // empty interval
        putAs(vendor.account(), hours, Map.of("version", 0, "hours", List.of(day(0, "09:00", "10:00"))))
                .andExpect(status().isBadRequest());
        putAs(vendor.account(), hours, Map.of("version", 0, "hours", List.of(day(8, "09:00", "10:00"))))
                .andExpect(status().isBadRequest());
        putAs(vendor.account(), hours, Map.of("version", 0, "hours", List.of(day(1, "9 am", "10:00"))))
                .andExpect(status().isBadRequest());
        putAs(vendor.account(), hours, Map.of("version", 0)).andExpect(status().isBadRequest());

        assertThat(outletVersion(vendor.outletId())).isZero();
        putAs(vendor.account(), hours, Map.of("version", 5, "hours", List.of(day(1, "09:00", "10:00"))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STALE_VERSION"));
    }

    // ---------------------------------------------------------------- vendor: manual closure

    @Test
    void manualCloseAndReopenOnlyToggleTheFlag() throws Exception {
        Account admin = newAdmin();
        Vendor vendor = newVendor(admin);

        postAs(vendor.account(), OWN + "/close", Map.of("version", 0)).andExpect(status().isOk())
                .andExpect(jsonPath("$.manuallyClosed").value(true))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.openNow").value(false));
        postAs(vendor.account(), OWN + "/close", Map.of("version", 1)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        postAs(vendor.account(), OWN + "/reopen", Map.of("version", 0)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_VERSION"));
        postAs(vendor.account(), OWN + "/reopen", Map.of("version", 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.manuallyClosed").value(false));
        postAs(vendor.account(), OWN + "/reopen", Map.of("version", 2)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));

        // An administrative suspension is independent of the manual flag, in both directions.
        postAs(admin, "/api/v1/admin/outlets/{id}/suspend", Map.of("version", 2), vendor.outletId())
                .andExpect(status().isOk());
        postAs(vendor.account(), OWN + "/close", Map.of("version", 3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUSPENDED"));
        postAs(admin, "/api/v1/admin/outlets/{id}/reinstate", Map.of("version", 4), vendor.outletId())
                .andExpect(status().isOk()).andExpect(jsonPath("$.manuallyClosed").value(true));
    }

    // ---------------------------------------------------------------- administrators

    @Test
    void suspensionAndReinstatementAreAuditedWithTheAdministrator() throws Exception {
        Account admin = newAdmin();
        Account otherAdmin = newAdmin();
        Vendor vendor = newVendor(admin);

        postAs(admin, "/api/v1/admin/outlets/{id}/suspend", Map.of("version", 0), vendor.outletId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUSPENDED"))
                .andExpect(jsonPath("$.vendorUserId").value(vendor.id()))
                .andExpect(jsonPath("$.version").value(1));
        postAs(otherAdmin, "/api/v1/admin/outlets/{id}/reinstate", Map.of("version", 1), vendor.outletId())
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));

        List<Map<String, Object>> events = auditEvents(vendor.outletId());
        assertThat(events).hasSize(2);
        assertThat(events.get(0)).containsEntry("actor_user_id", admin.id())
                .containsEntry("action", "OUTLET_SUSPENDED").containsEntry("target_type", "OUTLET");
        assertThat(events.get(1)).containsEntry("actor_user_id", otherAdmin.id())
                .containsEntry("action", "OUTLET_REINSTATED");
        assertThat(events.get(1).get("occurred_at")).isNotNull();
    }

    @Test
    void invalidOrStaleAdministrativeChangesAreConflictsAndNotAudited() throws Exception {
        Account admin = newAdmin();
        Vendor vendor = newVendor(admin);
        String suspend = "/api/v1/admin/outlets/{id}/suspend";
        String reinstate = "/api/v1/admin/outlets/{id}/reinstate";

        postAs(admin, reinstate, Map.of("version", 0), vendor.outletId()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        postAs(admin, suspend, Map.of("version", 9), vendor.outletId()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_VERSION"));
        postAs(admin, suspend, Map.of("version", 0), vendor.outletId()).andExpect(status().isOk());
        postAs(admin, suspend, Map.of("version", 1), vendor.outletId()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        postAs(admin, suspend, Map.of("version", 0), UUID.randomUUID()).andExpect(status().isNotFound());

        assertThat(auditEvents(vendor.outletId())).hasSize(1);
    }

    @Test
    void nonAdministratorsCannotPerformAuditedActions() throws Exception {
        Account admin = newAdmin();
        Vendor vendor = newVendor(admin);
        Account student = newStudent();

        for (Account notAdmin : List.of(student, vendor.account())) {
            postAs(notAdmin, "/api/v1/admin/outlets/{id}/suspend", Map.of("version", 0), vendor.outletId())
                    .andExpect(status().isForbidden());
            postAs(notAdmin, "/api/v1/admin/outlets/{id}/reinstate", Map.of("version", 0), vendor.outletId())
                    .andExpect(status().isForbidden());
            getAs(notAdmin, "/api/v1/admin/outlets").andExpect(status().isForbidden());
        }
        assertThat(auditEvents(vendor.outletId())).isEmpty();
        assertThat(jdbc.queryForObject("select status from outlets where id = ?", String.class, vendor.outletId()))
                .isEqualTo("ACTIVE");
    }

    @Test
    void adminListsOutletsByStatus() throws Exception {
        Account admin = newAdmin();
        Vendor vendor = newVendor(admin);
        postAs(admin, "/api/v1/admin/outlets/{id}/suspend", Map.of("version", 0), vendor.outletId())
                .andExpect(status().isOk());

        getAs(admin, "/api/v1/admin/outlets?status=SUSPENDED&size=50").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].status").value(org.hamcrest.Matchers.everyItem(
                        org.hamcrest.Matchers.is("SUSPENDED"))));
        getAs(admin, "/api/v1/admin/outlets?size=51").andExpect(status().isBadRequest());
        getAs(admin, "/api/v1/admin/outlets?status=CLOSED").andExpect(status().isBadRequest());
    }

    // ---------------------------------------------------------------- helpers

    private static Map<String, Object> details(long version, String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("version", version);
        body.put("name", name);
        body.put("location", "Main Gate");
        return body;
    }

    private static Map<String, Object> day(int dayOfWeek, String opensAt, String closesAt) {
        return Map.of("dayOfWeek", dayOfWeek, "opensAt", opensAt, "closesAt", closesAt);
    }
}
