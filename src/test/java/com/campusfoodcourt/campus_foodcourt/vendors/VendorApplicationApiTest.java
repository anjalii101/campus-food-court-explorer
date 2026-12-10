package com.campusfoodcourt.campus_foodcourt.vendors;

import com.campusfoodcourt.campus_foodcourt.entity.AccountStatus;
import com.campusfoodcourt.campus_foodcourt.support.AbstractVendorApiTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Vendor applications end to end through HTTP: submission, history, approval, rejection and their rules. */
class VendorApplicationApiTest extends AbstractVendorApiTest {

    // ---------------------------------------------------------------- submission

    @Test
    void studentSubmitsAPendingApplicationAndKeepsTheirRole() throws Exception {
        Account student = newStudent();
        Map<String, Object> body = applicationBody("  Chai Corner  ");
        body.put("proposedDescription", "   ");

        MvcResult result = submit(student, body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.proposedName").value("Chai Corner"))
                .andExpect(jsonPath("$.proposedDescription").doesNotExist())
                .andExpect(jsonPath("$.proposedLocation").value("Library Lawn"))
                .andExpect(jsonPath("$.decidedAt").doesNotExist())
                .andExpect(jsonPath("$.outletId").doesNotExist())
                .andReturn();
        String id = body(result).path("id").asText();

        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo("/api/v1/vendor-applications/me/" + id);
        assertThat(roleOf(student.id())).as("submission does not change the role").isEqualTo("ROLE_USER");
        assertThat(jdbc.queryForMap("select applicant_user_id, status, proposed_description from vendor_applications"
                + " where id = ?", UUID.fromString(id)))
                .containsEntry("applicant_user_id", student.id())
                .containsEntry("status", "PENDING")
                .containsEntry("proposed_description", null);
    }

    @Test
    void clientCannotChooseStatusApplicantOrOutlet() throws Exception {
        Account student = newStudent();
        Account other = newStudent();
        Map<String, Object> body = applicationBody(uniqueName("Sneaky"));
        body.put("status", "APPROVED");
        body.put("applicantUserId", other.id());
        body.put("outletId", UUID.randomUUID().toString());
        body.put("reviewedByUserId", other.id());

        submit(student, body).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.outletId").doesNotExist());
        assertThat(jdbc.queryForObject("select count(*) from vendor_applications where applicant_user_id = ?",
                Integer.class, other.id())).isZero();
    }

    @Test
    void secondPendingApplicationIsAConflict() throws Exception {
        Account student = newStudent();
        submit(student, applicationBody(uniqueName("First"))).andExpect(status().isCreated());

        submit(student, applicationBody(uniqueName("Second")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_APPLICATION"))
                .andExpect(jsonPath("$.detail").value("You already have a pending vendor application"));
        assertThat(jdbc.queryForObject("select count(*) from vendor_applications where applicant_user_id = ?",
                Integer.class, student.id())).isOne();
    }

    @Test
    void invalidInputIsRejectedWithFieldErrors() throws Exception {
        Account student = newStudent();
        Map<String, Object> body = applicationBody(" ");
        body.put("proposedLocation", "x".repeat(201));
        body.put("proposedContactEmail", "not-an-email");
        body.put("proposedContactPhone", "call me maybe");
        body.put("proposedDescription", "d".repeat(1001));

        submit(student, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.proposedName").exists())
                .andExpect(jsonPath("$.errors.proposedLocation").exists())
                .andExpect(jsonPath("$.errors.proposedContactEmail").exists())
                .andExpect(jsonPath("$.errors.proposedContactPhone").exists())
                .andExpect(jsonPath("$.errors.proposedDescription").exists());

        Map<String, Object> tooLongName = applicationBody("n".repeat(101));
        submit(student, tooLongName).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.proposedName").exists());

        mvc.perform(bearer(post("/api/v1/vendor-applications"), student)
                        .contentType("application/json").content("{not json"))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("select count(*) from vendor_applications where applicant_user_id = ?",
                Integer.class, student.id())).isZero();
    }

    @Test
    void anonymousCannotApply() throws Exception {
        mvc.perform(jsonBody(post("/api/v1/vendor-applications"), applicationBody("Anon")))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/vendor-applications/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void vendorCannotApplyAgainAlthoughItInheritsRoleUser() throws Exception {
        Vendor vendor = newVendor(newAdmin());

        submit(vendor.account(), applicationBody(uniqueName("Second outlet")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Only student accounts can apply to become a vendor"));
        assertThat(jdbc.queryForObject("select count(*) from vendor_applications where applicant_user_id = ?",
                Integer.class, vendor.id())).isOne();
    }

    @Test
    void administratorCannotApply() throws Exception {
        Account admin = newAdmin();
        submit(admin, applicationBody(uniqueName("Admin outlet"))).andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @EnumSource(value = AccountStatus.class, names = {"SUSPENDED", "DEACTIVATED"})
    void inactiveUserCannotApply(AccountStatus inactive) throws Exception {
        Account student = newStudent();
        setStatus(student.id(), inactive);

        // Inactive accounts cannot authenticate at all (existing account-status behaviour).
        submit(student, applicationBody(uniqueName("Inactive"))).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("select count(*) from vendor_applications where applicant_user_id = ?",
                Integer.class, student.id())).isZero();
    }

    // ---------------------------------------------------------------- history

    @Test
    void historyShowsOnlyTheCallersApplicationsNewestFirstWithTheRejectionReason() throws Exception {
        Account admin = newAdmin();
        Account student = newStudent();
        Account other = newStudent();
        UUID first = idOf(submit(student, applicationBody(uniqueName("First"))).andReturn());
        reject(admin, first, 0, "Location is not available this term").andExpect(status().isOk());
        UUID second = idOf(submit(student, applicationBody(uniqueName("Second"))).andExpect(status().isCreated())
                .andReturn());
        submit(other, applicationBody(uniqueName("Other"))).andExpect(status().isCreated());

        JsonNode history = body(getAs(student, "/api/v1/vendor-applications/me").andExpect(status().isOk())
                .andReturn());

        assertThat(history).hasSize(2);
        assertThat(history.get(0).path("id").asText()).isEqualTo(second.toString());
        assertThat(history.get(0).path("status").asText()).isEqualTo("PENDING");
        assertThat(history.get(1).path("id").asText()).isEqualTo(first.toString());
        assertThat(history.get(1).path("status").asText()).isEqualTo("REJECTED");
        assertThat(history.get(1).path("rejectionReason").asText()).isEqualTo("Location is not available this term");
        assertThat(history.get(1).path("decidedAt").asText()).isNotBlank();
        // Nothing about administrators or internals.
        List<String> fields = new ArrayList<>();
        history.get(1).fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder("id", "status", "proposedName", "proposedDescription",
                "proposedLocation", "proposedContactPhone", "proposedContactEmail", "submittedAt", "decidedAt",
                "rejectionReason", "outletId");
    }

    @Test
    void applicantCannotReadSomeoneElsesApplication() throws Exception {
        Account owner = newStudent();
        Account other = newStudent();
        UUID id = idOf(submit(owner, applicationBody(uniqueName("Private"))).andReturn());

        getAs(owner, "/api/v1/vendor-applications/me/{id}", id).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()));
        MvcResult foreign = getAs(other, "/api/v1/vendor-applications/me/{id}", id)
                .andExpect(status().isNotFound()).andReturn();
        MvcResult unknown = getAs(other, "/api/v1/vendor-applications/me/{id}", UUID.randomUUID())
                .andExpect(status().isNotFound()).andReturn();
        // Identical apart from "instance", which only echoes the requested path.
        ObjectNode foreignProblem =
                (ObjectNode) body(foreign);
        ObjectNode unknownProblem =
                (ObjectNode) body(unknown);
        foreignProblem.remove("instance");
        unknownProblem.remove("instance");
        assertThat(foreignProblem).as("indistinguishable from an unknown id").isEqualTo(unknownProblem);
        // The administrative view is closed to applicants.
        getAs(other, "/api/v1/admin/vendor-applications/{id}", id).andExpect(status().isForbidden());
        getAs(owner, "/api/v1/admin/vendor-applications/{id}", id).andExpect(status().isForbidden());
    }

    @Test
    void approvedApplicationKeepsTheOriginalDetailsAfterTheOutletChanges() throws Exception {
        Account admin = newAdmin();
        String originalName = uniqueName("Original");
        Vendor vendor = newVendor(admin, originalName);

        putAs(vendor.account(), "/api/v1/vendor/outlet", Map.of("version", outletVersion(vendor.outletId()),
                "name", uniqueName("Renamed"), "location", "Main Gate")).andExpect(status().isOk());

        JsonNode history = body(getAs(vendor.account(), "/api/v1/vendor-applications/me").andExpect(status().isOk())
                .andReturn());
        assertThat(history).hasSize(1);
        assertThat(history.get(0).path("proposedName").asText()).isEqualTo(originalName);
        assertThat(history.get(0).path("proposedLocation").asText()).isEqualTo("Library Lawn");
        assertThat(history.get(0).path("outletId").asText()).isEqualTo(vendor.outletId().toString());
    }

    // ---------------------------------------------------------------- approval

    @Test
    void approvalCreatesTheOutletPromotesTheApplicantAndIsAudited() throws Exception {
        Account admin = newAdmin();
        Account student = newStudent();
        String name = uniqueName("Approved");
        UUID id = idOf(submit(student, applicationBody(name)).andReturn());
        Instant before = Instant.now().minusSeconds(1);

        JsonNode approved = body(approve(admin, id, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.reviewedByUserId").value(admin.id()))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.applicant.userId").value(student.id()))
                .andReturn());
        UUID outletId = UUID.fromString(approved.path("outletId").asText());

        assertThat(roleOf(student.id())).isEqualTo("ROLE_VENDOR");
        Map<String, Object> outlet = jdbc.queryForMap("select vendor_user_id, name, description, location,"
                + " contact_phone, contact_email, status, manually_closed from outlets where id = ?", outletId);
        assertThat(outlet).containsEntry("vendor_user_id", student.id()).containsEntry("name", name)
                .containsEntry("description", "Dosa and filter coffee").containsEntry("location", "Library Lawn")
                .containsEntry("contact_phone", "+91 98765 43210").containsEntry("contact_email", "counter@outlet.test")
                .containsEntry("status", "ACTIVE").containsEntry("manually_closed", false);
        assertThat(jdbc.queryForObject("select count(*) from outlet_operating_hours where outlet_id = ?",
                Integer.class, outletId)).as("hours are set by the vendor later").isZero();

        List<Map<String, Object>> events = auditEvents(id);
        assertThat(events).hasSize(1);
        assertThat(events.get(0)).containsEntry("actor_user_id", admin.id())
                .containsEntry("action", "VENDOR_APPLICATION_APPROVED").containsEntry("target_type", "VENDOR_APPLICATION");
        assertThat(((java.sql.Timestamp) events.get(0).get("occurred_at")).toInstant()).isAfter(before);
        Map<String, Object> decision = jdbc.queryForMap("select reviewed_by_user_id, reviewed_at from vendor_applications"
                + " where id = ?", id);
        assertThat(decision).containsEntry("reviewed_by_user_id", admin.id());

        // The applicant's existing access token is now a vendor token: roles are loaded on every request.
        getAs(student, "/api/v1/vendor/outlet").andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(outletId.toString()));
    }

    @Test
    void staleVersionIsAConflictAndLeavesTheApplicationPending() throws Exception {
        Account admin = newAdmin();
        Account student = newStudent();
        UUID id = idOf(submit(student, applicationBody(uniqueName("Stale"))).andReturn());

        approve(admin, id, 7).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STALE_VERSION"));
        reject(admin, id, 3, "Not this time, sorry").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_VERSION"));

        assertThat(statusOf(id)).isEqualTo("PENDING");
        assertThat(roleOf(student.id())).isEqualTo("ROLE_USER");
        assertThat(auditEvents(id)).isEmpty();
    }

    @Test
    void decidedApplicationsCannotBeDecidedAgain() throws Exception {
        Account admin = newAdmin();
        Vendor vendor = newVendor(admin);
        approve(admin, vendor.applicationId(), 1).andExpect(status().isConflict());
        reject(admin, vendor.applicationId(), 1, "Changed my mind entirely").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));

        Account student = newStudent();
        UUID rejected = idOf(submit(student, applicationBody(uniqueName("Rejected"))).andReturn());
        reject(admin, rejected, 0, "Duplicate of an existing outlet").andExpect(status().isOk());
        approve(admin, rejected, 1).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertThat(roleOf(student.id())).isEqualTo("ROLE_USER");
        assertThat(auditEvents(vendor.applicationId())).hasSize(1);
    }

    @Test
    void onlyAdministratorsCanReviewApplications() throws Exception {
        Account admin = newAdmin();
        Account student = newStudent();
        Vendor vendor = newVendor(admin);
        UUID id = idOf(submit(student, applicationBody(uniqueName("Review"))).andReturn());

        for (Account notAdmin : List.of(student, vendor.account())) {
            approve(notAdmin, id, 0).andExpect(status().isForbidden());
            reject(notAdmin, id, 0, "I reject my own application").andExpect(status().isForbidden());
            getAs(notAdmin, "/api/v1/admin/vendor-applications").andExpect(status().isForbidden());
        }
        mvc.perform(jsonBody(post("/api/v1/admin/vendor-applications/{id}/approve", id), Map.of("version", 0)))
                .andExpect(status().isUnauthorized());

        assertThat(statusOf(id)).isEqualTo("PENDING");
        assertThat(auditEvents(id)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = AccountStatus.class, names = {"SUSPENDED", "DEACTIVATED"})
    void inactiveApplicantCannotBeApprovedAndTheApplicationStaysPending(AccountStatus inactive) throws Exception {
        Account admin = newAdmin();
        Account student = newStudent();
        UUID id = idOf(submit(student, applicationBody(uniqueName("Inactive"))).andReturn());
        setStatus(student.id(), inactive);

        approve(admin, id, 0).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("APPLICANT_NOT_ACTIVE"));

        assertThat(statusOf(id)).isEqualTo("PENDING");
        assertThat(roleOf(student.id())).isEqualTo("ROLE_USER");
        assertThat(jdbc.queryForObject("select count(*) from outlets where vendor_user_id = ?", Integer.class,
                student.id())).isZero();
        assertThat(auditEvents(id)).isEmpty();
        getAs(admin, "/api/v1/admin/vendor-applications/{id}", id).andExpect(status().isOk())
                .andExpect(jsonPath("$.applicant.accountStatus").value(inactive.name()));
    }

    @Test
    void failedApprovalRollsBackEverything() throws Exception {
        Account admin = newAdmin();
        String taken = uniqueName("Taken");
        newVendor(admin, taken);
        Account student = newStudent();
        UUID id = idOf(submit(student, applicationBody(taken.toUpperCase())).andReturn());

        approve(admin, id, 0).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OUTLET_NAME_TAKEN"))
                .andExpect(jsonPath("$.detail").value("Another outlet already uses this name"));

        assertThat(statusOf(id)).isEqualTo("PENDING");
        assertThat(roleOf(student.id())).isEqualTo("ROLE_USER");
        assertThat(jdbc.queryForObject("select count(*) from outlets where vendor_user_id = ?", Integer.class,
                student.id())).isZero();
        assertThat(auditEvents(id)).isEmpty();
        assertThat(jdbc.queryForObject("select version from vendor_applications where id = ?", Long.class, id))
                .isZero();
    }

    @Test
    void applicantWhoAlreadyOwnsAnOutletCannotBeApprovedAndNothingChanges() throws Exception {
        Account admin = newAdmin();
        Account student = newStudent();
        UUID id = idOf(submit(student, applicationBody(uniqueName("Second"))).andReturn());
        // An outlet that already belongs to this ROLE_USER account (e.g. created before the approval workflow existed).
        UUID existing = jdbc.queryForObject("insert into outlets (id, vendor_user_id, name, location, status,"
                + " created_at, updated_at) values (gen_random_uuid(), ?, ?, 'Gate', 'ACTIVE', now(), now())"
                + " returning id", UUID.class, student.id(), uniqueName("Pre-existing"));

        approve(admin, id, 0).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VENDOR_ALREADY_HAS_OUTLET"))
                .andExpect(jsonPath("$.detail").value("This user already owns an outlet"));

        assertThat(statusOf(id)).isEqualTo("PENDING");
        assertThat(roleOf(student.id())).isEqualTo("ROLE_USER");
        assertThat(jdbc.queryForList("select id from outlets where vendor_user_id = ?", UUID.class, student.id()))
                .containsExactly(existing);
        assertThat(jdbc.queryForObject("select outlet_id from vendor_applications where id = ?", UUID.class, id))
                .isNull();
        assertThat(jdbc.queryForObject("select version from vendor_applications where id = ?", Long.class, id))
                .isZero();
        assertThat(auditEvents(id)).isEmpty();
    }

    @Test
    void conflictResponsesDoNotRevealDatabaseInternals() throws Exception {
        Account admin = newAdmin();
        String taken = uniqueName("Internals");
        newVendor(admin, taken);
        Account student = newStudent();
        UUID id = idOf(submit(student, applicationBody(taken)).andReturn());

        String response = approve(admin, id, 0).andExpect(status().isConflict()).andReturn().getResponse()
                .getContentAsString();
        assertThat(response).doesNotContainIgnoringCase("uk_outlets").doesNotContainIgnoringCase("constraint")
                .doesNotContainIgnoringCase("sql").doesNotContainIgnoringCase("insert");
    }

    // ---------------------------------------------------------------- rejection

    @Test
    void rejectionRecordsTheReasonKeepsTheRoleAndAllowsReapplying() throws Exception {
        Account admin = newAdmin();
        Account student = newStudent();
        UUID id = idOf(submit(student, applicationBody(uniqueName("Rejected"))).andReturn());

        reject(admin, id, 0, "   The proposed location is already taken.  ").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.rejectionReason").value("The proposed location is already taken."))
                .andExpect(jsonPath("$.reviewedByUserId").value(admin.id()))
                .andExpect(jsonPath("$.outletId").doesNotExist());

        assertThat(roleOf(student.id())).isEqualTo("ROLE_USER");
        assertThat(auditEvents(id)).singleElement()
                .satisfies(e -> assertThat(e).containsEntry("actor_user_id", admin.id())
                        .containsEntry("action", "VENDOR_APPLICATION_REJECTED"));

        // Reapply immediately; the rejected application stays in the history.
        UUID again = idOf(submit(student, applicationBody(uniqueName("Again"))).andExpect(status().isCreated())
                .andReturn());
        assertThat(statusOf(id)).isEqualTo("REJECTED");
        assertThat(statusOf(again)).isEqualTo("PENDING");
    }

    @Test
    void suspendedApplicantsApplicationCanBeRejected() throws Exception {
        Account admin = newAdmin();
        Account student = newStudent();
        UUID id = idOf(submit(student, applicationBody(uniqueName("Suspended"))).andReturn());
        setStatus(student.id(), AccountStatus.SUSPENDED);

        reject(admin, id, 0, "Account is under investigation").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));
        assertThat(roleOf(student.id())).isEqualTo("ROLE_USER");
    }

    @Test
    void rejectionNeedsAMeaningfulReason() throws Exception {
        Account admin = newAdmin();
        Account student = newStudent();
        UUID id = idOf(submit(student, applicationBody(uniqueName("Reason"))).andReturn());

        for (String reason : new String[]{null, "", "      ", "too short", "  short  \n ", "r".repeat(1001)}) {
            reject(admin, id, 0, reason).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.reason").exists());
        }
        reject(admin, id, 0, "Ten chars!").andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- admin queue

    @Test
    void adminQueueIsPaginatedFilterableAndShowsTheApplicant() throws Exception {
        Account admin = newAdmin();
        Account student = newStudent();
        UUID id = idOf(submit(student, applicationBody(uniqueName("Queued"))).andReturn());

        JsonNode page = body(getAs(admin, "/api/v1/admin/vendor-applications?status=PENDING&size=50")
                .andExpect(status().isOk()).andReturn());
        assertThat(page.path("size").asInt()).isEqualTo(50);
        assertThat(page.path("items")).allSatisfy(item -> assertThat(item.path("status").asText()).isEqualTo("PENDING"));

        JsonNode detail = body(getAs(admin, "/api/v1/admin/vendor-applications/{id}", id).andExpect(status().isOk())
                .andReturn());
        assertThat(detail.path("applicant").path("email").asText()).isEqualTo(student.email());
        assertThat(detail.path("applicant").path("name").asText()).isEqualTo("Test User");
        assertThat(detail.path("applicant").path("accountStatus").asText()).isEqualTo("ACTIVE");
        assertThat(detail.path("version").asLong()).isZero();
        assertThat(detail.toString()).doesNotContain("password").doesNotContain("$2a$");

        getAs(admin, "/api/v1/admin/vendor-applications?status=APPROVED").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == '" + id + "')]").isEmpty());
        getAs(admin, "/api/v1/admin/vendor-applications?size=51").andExpect(status().isBadRequest());
        getAs(admin, "/api/v1/admin/vendor-applications?page=-1").andExpect(status().isBadRequest());
        getAs(admin, "/api/v1/admin/vendor-applications?status=WITHDRAWN").andExpect(status().isBadRequest());
        getAs(admin, "/api/v1/admin/vendor-applications/{id}", UUID.randomUUID()).andExpect(status().isNotFound());
        getAs(admin, "/api/v1/admin/vendor-applications/not-a-uuid").andExpect(status().isBadRequest());
    }

    @Test
    void adminQueueIsOldestFirst() throws Exception {
        Account admin = newAdmin();
        UUID older = idOf(submit(newStudent(), applicationBody(uniqueName("Older"))).andReturn());
        UUID newer = idOf(submit(newStudent(), applicationBody(uniqueName("Newer"))).andReturn());

        List<String> ids = new ArrayList<>();
        int page = 0;
        JsonNode body;
        do {
            body = body(getAs(admin, "/api/v1/admin/vendor-applications?status=PENDING&size=50&page=" + page++)
                    .andExpect(status().isOk()).andReturn());
            body.path("items").forEach(item -> ids.add(item.path("id").asText()));
        } while (page < body.path("totalPages").asInt());

        assertThat(ids).contains(older.toString(), newer.toString());
        assertThat(ids.indexOf(older.toString())).isLessThan(ids.indexOf(newer.toString()));
    }

    // ---------------------------------------------------------------- helpers

    private UUID idOf(MvcResult result) throws Exception {
        return UUID.fromString(body(result).path("id").asText());
    }

    private String statusOf(UUID applicationId) {
        return jdbc.queryForObject("select status from vendor_applications where id = ?", String.class, applicationId);
    }
}
