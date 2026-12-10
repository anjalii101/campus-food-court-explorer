package com.campusfoodcourt.campus_foodcourt.validation;

import com.campusfoodcourt.campus_foodcourt.support.AbstractVendorApiTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Audit item F1, end to end against the embedded PostgreSQL: names, locations and rejection reasons made of Unicode
 * whitespace used to pass {@code @NotBlank} (which only trims up to U+0020), became empty in the service and failed
 * with HTTP 500; a rejection reason could be stored with fewer than 10 characters. They are now 400, and the 10
 * character minimum applies to the value that is stored.
 */
class UnicodeWhitespaceInputApiTest extends AbstractVendorApiTest {

    private static final String OWN_OUTLET = "/api/v1/vendor/outlet";

    /** Ideographic space, no-break space, narrow no-break space + em space, NEL, mixed with ASCII whitespace. */
    @ParameterizedTest
    @ValueSource(strings = {"　", " ", "  ", "\u0085", " 　\t "})
    void whitespaceOnlyApplicationNameOrLocationIsABadRequest(String blank) throws Exception {
        Account student = newStudent();
        submit(student, applicationBody(blank)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.proposedName").exists());

        Map<String, Object> blankLocation = applicationBody(uniqueName("Location"));
        blankLocation.put("proposedLocation", blank);
        submit(student, blankLocation).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.proposedLocation").exists());

        assertThat(jdbc.queryForObject("select count(*) from vendor_applications where applicant_user_id = ?",
                Integer.class, student.id())).isZero();
    }

    @Test
    void applicationValuesAreStoredWithoutSurroundingUnicodeWhitespace() throws Exception {
        Account student = newStudent();
        String name = uniqueName("Chai Corner"); // inner whitespace is kept
        Map<String, Object> body = applicationBody("　 " + name + "  ");
        body.put("proposedDescription", "　 ");
        body.put("proposedLocation", " Library Lawn　");
        body.put("proposedContactPhone", "　+91 98765 43210 ");
        body.put("proposedContactEmail", " counter@outlet.test　");

        JsonNode created = body(submit(student, body).andExpect(status().isCreated()).andReturn());
        assertThat(created.path("proposedName").asText()).isEqualTo(name);

        Map<String, Object> row = jdbc.queryForMap("select proposed_name, proposed_description, proposed_location,"
                + " proposed_contact_phone, proposed_contact_email from vendor_applications where id = ?",
                UUID.fromString(created.path("id").asText()));
        assertThat(row).containsEntry("proposed_name", name)
                .containsEntry("proposed_description", null)
                .containsEntry("proposed_location", "Library Lawn")
                .containsEntry("proposed_contact_phone", "+91 98765 43210")
                .containsEntry("proposed_contact_email", "counter@outlet.test");
    }

    @ParameterizedTest
    @ValueSource(strings = {"　", " ", "  ", "\u0085", " 　\t "})
    void whitespaceOnlyOutletNameOrLocationIsABadRequest(String blank) throws Exception {
        Vendor vendor = newVendor(newAdmin());
        putAs(vendor.account(), OWN_OUTLET, details(blank, "Main Gate")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.name").exists());
        putAs(vendor.account(), OWN_OUTLET, details(uniqueName("Renamed"), blank)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.location").exists());
        assertThat(outletVersion(vendor.outletId())).isZero();
    }

    @Test
    void outletDetailsAreStoredWithoutSurroundingUnicodeWhitespace() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        String name = uniqueName("Renamed");
        putAs(vendor.account(), OWN_OUTLET, details("　" + name + " ", " Main Gate　"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(name))
                .andExpect(jsonPath("$.location").value("Main Gate"));
        assertThat(jdbc.queryForMap("select name, location from outlets where id = ?", vendor.outletId()))
                .containsEntry("name", name).containsEntry("location", "Main Gate");
    }

    @Test
    void rejectionReasonMustHaveTenCharactersAfterUnicodeWhitespaceIsRemoved() throws Exception {
        Account admin = newAdmin();
        UUID id = UUID.fromString(body(submit(newStudent(), applicationBody(uniqueName("Reason")))
                .andExpect(status().isCreated()).andReturn()).path("id").asText());

        // Passed the old check (10+ characters including the ideographic spaces) and was stored as "abc".
        reject(admin, id, 0, "　".repeat(7) + "abc").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.reason").exists());
        // Used to be a 500.
        reject(admin, id, 0, "　".repeat(12)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.reason").exists());
        reject(admin, id, 0, " Too short 　").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.reason").exists());
        assertThat(jdbc.queryForObject("select status from vendor_applications where id = ?", String.class, id))
                .isEqualTo("PENDING");

        reject(admin, id, 0, " 　Ten chars! ").andExpect(status().isOk())
                .andExpect(jsonPath("$.rejectionReason").value("Ten chars!"));
        assertThat(jdbc.queryForObject("select rejection_reason from vendor_applications where id = ?",
                String.class, id)).isEqualTo("Ten chars!");
    }

    private static Map<String, Object> details(String name, String location) {
        Map<String, Object> body = new HashMap<>();
        body.put("version", 0);
        body.put("name", name);
        body.put("location", location);
        return body;
    }
}
