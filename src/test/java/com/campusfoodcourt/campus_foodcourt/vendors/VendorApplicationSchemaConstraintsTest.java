package com.campusfoodcourt.campus_foodcourt.vendors;

import com.campusfoodcourt.campus_foodcourt.support.AbstractCatalogIntegrationTest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * The V10 constraints enforced by PostgreSQL itself, written with plain SQL so that no application check is involved.
 * Embedded PostgreSQL only.
 */
class VendorApplicationSchemaConstraintsTest extends AbstractCatalogIntegrationTest {

    private static final String INSERT = "insert into vendor_applications (id, applicant_user_id, status, proposed_name,"
            + " proposed_location, outlet_id, reviewed_by_user_id, reviewed_at, rejection_reason, version, created_at,"
            + " updated_at) values (gen_random_uuid(), ?, ?, ?, 'Library Lawn', ?, ?, ?, ?, ?, now(), now())"
            + " returning id";

    private UUID insert(long applicant, String status, UUID outletId, Long reviewer, boolean reviewed, String reason) {
        return insert(applicant, status, unique("Proposed"), outletId, reviewer, reviewed, reason, 0);
    }

    private UUID insert(long applicant, String status, String name, UUID outletId, Long reviewer, boolean reviewed,
                        String reason, long version) {
        return jdbc.queryForObject(INSERT, UUID.class, applicant, status, name, outletId, reviewer,
                reviewed ? java.sql.Timestamp.from(T0) : null, reason, version);
    }

    private UUID pending(long applicant) {
        return insert(applicant, "PENDING", null, null, false, null);
    }

    private UUID approved(long applicant, UUID outletId, long reviewer) {
        return insert(applicant, "APPROVED", outletId, reviewer, true, null);
    }

    private UUID rejected(long applicant, long reviewer) {
        return insert(applicant, "REJECTED", null, reviewer, true, "Not a fit this term");
    }

    // ---------------------------------------------------------------- valid rows

    @Test
    void validRowsOfEveryStatusAreAccepted() {
        long reviewer = insertUser();
        assertThatCode(() -> pending(insertUser())).doesNotThrowAnyException();
        long vendor = insertUser();
        assertThatCode(() -> approved(vendor, insertOutlet(vendor, unique("Outlet")), reviewer))
                .doesNotThrowAnyException();
        assertThatCode(() -> rejected(insertUser(), reviewer)).doesNotThrowAnyException();
    }

    @Test
    void versionDefaultsToZero() {
        long user = insertUser();
        UUID id = jdbc.queryForObject("insert into vendor_applications (id, applicant_user_id, status, proposed_name,"
                + " proposed_location, created_at, updated_at) values (gen_random_uuid(), ?, 'PENDING', 'Default',"
                + " 'Gate', now(), now()) returning id", UUID.class, user);
        assertThat(jdbc.queryForObject("select version from vendor_applications where id = ?", Long.class, id)).isZero();
    }

    // ---------------------------------------------------------------- status and decision consistency

    /*
     * PostgreSQL evaluates CHECK constraints in alphabetical order of their names, so each invalid row below is built to
     * violate exactly the constraint under test (and the assertion names it).
     */

    @Test
    void statusMustBeOneOfTheThreeValues() {
        long reviewer = insertUser();
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_status",
                () -> insert(insertUser(), "WITHDRAWN", null, reviewer, true, null));
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_status",
                () -> insert(insertUser(), "pending", null, reviewer, true, null));
    }

    @Test
    void approvedRequiresAnOutletAndOnlyApprovedMayHaveOne() {
        long reviewer = insertUser();
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_approved_has_outlet",
                () -> insert(insertUser(), "APPROVED", null, reviewer, true, null));

        long applicant = insertUser();
        UUID outlet = insertOutlet(applicant, unique("Outlet"));
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_approved_has_outlet",
                () -> insert(applicant, "PENDING", outlet, null, false, null));
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_approved_has_outlet",
                () -> insert(applicant, "REJECTED", outlet, reviewer, true, "Some reason here"));
    }

    @Test
    void pendingHasNoDecisionAndDecidedApplicationsHaveOne() {
        long reviewer = insertUser();
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_pending_undecided",
                () -> insert(insertUser(), "PENDING", null, reviewer, true, null));
        long vendor = insertUser();
        UUID outlet = insertOutlet(vendor, unique("Outlet"));
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_pending_undecided",
                () -> insert(vendor, "APPROVED", outlet, null, false, null));
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_pending_undecided",
                () -> insert(insertUser(), "REJECTED", null, null, false, "Some reason here"));
    }

    @Test
    void reviewerAndDecisionTimeGoTogether() {
        long vendor = insertUser();
        UUID outlet = insertOutlet(vendor, unique("Outlet"));
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_review_consistent",
                () -> insert(vendor, "APPROVED", outlet, null, true, null));
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_review_consistent",
                () -> insert(insertUser(), "REJECTED", null, null, true, "Some reason here"));
        // A pending row with a reviewer but no decision time violates the consistency rule as well.
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_review_consistent",
                () -> insert(insertUser(), "PENDING", null, insertUser(), false, null));
    }

    @Test
    void rejectedRequiresANonBlankReasonAndOnlyRejectedMayHaveOne() {
        long reviewer = insertUser();
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_rejection_reason",
                () -> insert(insertUser(), "REJECTED", null, reviewer, true, null));
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_rejection_reason",
                () -> insert(insertUser(), "PENDING", null, null, false, "Reason on a pending row"));
        for (String blank : List.of("", "   ", " \t\n ")) {
            assertViolates(CHECK_VIOLATION, "ck_vendor_applications_rejection_reason_not_blank",
                    () -> insert(insertUser(), "REJECTED", null, reviewer, true, blank));
        }
    }

    @Test
    void proposedNameAndLocationMustNotBeBlank() {
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_proposed_name_not_blank",
                () -> insert(insertUser(), "PENDING", "   ", null, null, false, null, 0));
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_proposed_location_not_blank",
                () -> jdbc.update("insert into vendor_applications (id, applicant_user_id, status, proposed_name,"
                        + " proposed_location, created_at, updated_at) values (gen_random_uuid(), ?, 'PENDING',"
                        + " 'Name', ' ', now(), now())", insertUser()));
    }

    @Test
    void versionIsNonNegativeAndUpdatedAtIsNotBeforeCreatedAt() {
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_version_non_negative",
                () -> insert(insertUser(), "PENDING", unique("Proposed"), null, null, false, null, -1));
        assertViolates(CHECK_VIOLATION, "ck_vendor_applications_updated_after_created",
                () -> jdbc.update("insert into vendor_applications (id, applicant_user_id, status, proposed_name,"
                        + " proposed_location, created_at, updated_at) values (gen_random_uuid(), ?, 'PENDING',"
                        + " 'Name', 'Gate', now(), now() - interval '1 second')", insertUser()));
    }

    @Test
    void columnLengthsMatchTheOutletColumns() {
        assertViolates(STRING_TOO_LONG, null,
                () -> insert(insertUser(), "PENDING", "n".repeat(101), null, null, false, null, 0));
        assertThatCode(() -> insert(insertUser(), "PENDING", "n".repeat(100), null, null, false, null, 0))
                .doesNotThrowAnyException();
    }

    // ---------------------------------------------------------------- uniqueness

    @Test
    void atMostOnePendingApplicationPerApplicant() {
        long applicant = insertUser();
        pending(applicant);
        assertViolates(UNIQUE_VIOLATION, "uk_vendor_applications_one_pending_per_applicant", () -> pending(applicant));
    }

    @Test
    void atMostOneApprovedApplicationPerApplicant() {
        long applicant = insertUser();
        long reviewer = insertUser();
        approved(applicant, insertOutlet(applicant, unique("Outlet")), reviewer);
        long otherOwner = insertUser();
        UUID secondOutlet = insertOutlet(otherOwner, unique("Outlet"));
        assertViolates(UNIQUE_VIOLATION, "uk_vendor_applications_one_approved_per_applicant",
                () -> approved(applicant, secondOutlet, reviewer));
    }

    @Test
    void anyNumberOfRejectedApplicationsAlongsideOnePendingAndOneApproved() {
        long applicant = insertUser();
        long reviewer = insertUser();
        rejected(applicant, reviewer);
        rejected(applicant, reviewer);
        rejected(applicant, reviewer);
        pending(applicant);
        approved(applicant, insertOutlet(applicant, unique("Outlet")), reviewer);
        assertThat(jdbc.queryForObject("select count(*) from vendor_applications where applicant_user_id = ?",
                Integer.class, applicant)).isEqualTo(5);
    }

    @Test
    void anOutletBelongsToAtMostOneApplication() {
        long vendor = insertUser();
        long reviewer = insertUser();
        UUID outlet = insertOutlet(vendor, unique("Outlet"));
        approved(vendor, outlet, reviewer);
        assertViolates(UNIQUE_VIOLATION, "uk_vendor_applications_outlet_id",
                () -> approved(insertUser(), outlet, reviewer));
    }

    // ---------------------------------------------------------------- foreign keys

    @Test
    void foreignKeysRequireExistingRows() {
        assertViolates(FOREIGN_KEY_VIOLATION, "fk_vendor_applications_applicant", () -> pending(-42));
        assertViolates(FOREIGN_KEY_VIOLATION, "fk_vendor_applications_reviewer",
                () -> rejected(insertUser(), -42));
        long vendor = insertUser();
        assertViolates(FOREIGN_KEY_VIOLATION, "fk_vendor_applications_outlet",
                () -> approved(vendor, UUID.randomUUID(), insertUser()));
    }

    @Test
    void historyIsNeverDeletedByCascade() {
        long applicant = insertUser();
        long reviewer = insertUser();
        UUID outlet = insertOutlet(applicant, unique("Outlet"));
        approved(applicant, outlet, reviewer);
        long rejectedApplicant = insertUser();
        rejected(rejectedApplicant, reviewer);

        assertViolates(FOREIGN_KEY_VIOLATION, "fk_vendor_applications_applicant",
                () -> jdbc.update("delete from users where id = ?", rejectedApplicant));
        assertViolates(FOREIGN_KEY_VIOLATION, "fk_vendor_applications_reviewer",
                () -> jdbc.update("delete from users where id = ?", reviewer));
        assertViolates(FOREIGN_KEY_VIOLATION, "fk_vendor_applications_outlet",
                () -> jdbc.update("delete from outlets where id = ?", outlet));
    }

    // ---------------------------------------------------------------- indexes

    @Test
    void expectedIndexesExist() {
        List<String> indexes = jdbc.queryForList("select indexname from pg_indexes where tablename in"
                + " ('vendor_applications', 'admin_audit_events')", String.class);
        assertThat(indexes).contains("uk_vendor_applications_one_pending_per_applicant",
                "uk_vendor_applications_one_approved_per_applicant", "idx_vendor_applications_status_created_at",
                "idx_vendor_applications_applicant_created_at", "idx_vendor_applications_reviewed_by",
                "uk_vendor_applications_outlet_id", "idx_admin_audit_events_target", "idx_admin_audit_events_actor");
        assertThat(jdbc.queryForObject("select indexdef from pg_indexes where indexname = ?", String.class,
                "uk_vendor_applications_one_pending_per_applicant"))
                .contains("UNIQUE").contains("WHERE").contains("'PENDING'");
        assertThat(jdbc.queryForObject("select indexdef from pg_indexes where indexname = ?", String.class,
                "uk_vendor_applications_one_approved_per_applicant"))
                .contains("UNIQUE").contains("WHERE").contains("'APPROVED'");
    }

    // ---------------------------------------------------------------- admin audit events

    private static final String AUDIT = "insert into admin_audit_events (id, actor_user_id, action, target_type,"
            + " target_id, occurred_at) values (gen_random_uuid(), ?, ?, ?, gen_random_uuid(), now())";

    @Test
    void auditEventsAcceptEachActionWithItsTargetType() {
        long actor = insertUser();
        assertThatCode(() -> {
            jdbc.update(AUDIT, actor, "VENDOR_APPLICATION_APPROVED", "VENDOR_APPLICATION");
            jdbc.update(AUDIT, actor, "VENDOR_APPLICATION_REJECTED", "VENDOR_APPLICATION");
            jdbc.update(AUDIT, actor, "OUTLET_SUSPENDED", "OUTLET");
            jdbc.update(AUDIT, actor, "OUTLET_REINSTATED", "OUTLET");
        }).doesNotThrowAnyException();
    }

    @Test
    void auditEventConstraints() {
        long actor = insertUser();
        assertViolates(CHECK_VIOLATION, "ck_admin_audit_events_action",
                () -> jdbc.update(AUDIT, actor, "USER_DELETED", "OUTLET"));
        assertViolates(CHECK_VIOLATION, "ck_admin_audit_events_target_type",
                () -> jdbc.update(AUDIT, actor, "OUTLET_SUSPENDED", "DISH"));
        assertViolates(CHECK_VIOLATION, "ck_admin_audit_events_action_matches_target",
                () -> jdbc.update(AUDIT, actor, "OUTLET_SUSPENDED", "VENDOR_APPLICATION"));
        assertViolates(CHECK_VIOLATION, "ck_admin_audit_events_action_matches_target",
                () -> jdbc.update(AUDIT, actor, "VENDOR_APPLICATION_APPROVED", "OUTLET"));
        assertViolates(FOREIGN_KEY_VIOLATION, "fk_admin_audit_events_actor",
                () -> jdbc.update(AUDIT, -42L, "OUTLET_SUSPENDED", "OUTLET"));
    }

    @Test
    void auditedAdministratorsCannotBeDeleted() {
        long actor = insertUser();
        jdbc.update(AUDIT, actor, "OUTLET_SUSPENDED", "OUTLET");
        assertViolates(FOREIGN_KEY_VIOLATION, "fk_admin_audit_events_actor",
                () -> jdbc.update("delete from users where id = ?", actor));
    }
}
