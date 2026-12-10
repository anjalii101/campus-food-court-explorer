package com.campusfoodcourt.campus_foodcourt.audit;

import com.campusfoodcourt.campus_foodcourt.outlets.OutletService;
import com.campusfoodcourt.campus_foodcourt.support.AbstractIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.Repository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.Method;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * admin_audit_events is append-only at the application level (narrow repository) and at the database level (V10
 * triggers rejecting UPDATE, DELETE and TRUNCATE). Embedded PostgreSQL only.
 * <p>
 * Every destructive statement is attempted inside a transaction that is always rolled back, so even if a trigger
 * were missing the test would fail without wiping audit rows other tests rely on.
 */
class AdminAuditAppendOnlyTest extends AbstractIntegrationTest {

    private static final String INSERT = "insert into admin_audit_events (id, actor_user_id, action, target_type,"
            + " target_id, occurred_at) values (gen_random_uuid(), ?, 'OUTLET_SUSPENDED', 'OUTLET', ?, now())"
            + " returning id";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate tx;
    @Autowired
    private AdminAuditEventRepository repository;
    @Autowired
    private AdminAuditService audit;
    @Autowired
    private OutletService outlets;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    // ---------------------------------------------------------------- insertion and reading still work

    @Test
    void insertsStillWorkAndTheFinderReturnsThem() {
        long actor = insertUser("ROLE_ADMIN");
        UUID target = UUID.randomUUID();
        UUID sqlInserted = jdbc.queryForObject(INSERT, UUID.class, actor, target);
        tx.executeWithoutResult(s -> audit.record(actor, AdminAuditAction.OUTLET_REINSTATED, target));

        List<AdminAuditEvent> events =
                repository.findByTargetTypeAndTargetIdOrderByOccurredAtAscIdAsc(AdminAuditTargetType.OUTLET, target);
        assertThat(events).hasSize(2);
        assertThat(events).extracting(AdminAuditEvent::getId).contains(sqlInserted);
        assertThat(events).extracting(AdminAuditEvent::getAction)
                .containsExactlyInAnyOrder(AdminAuditAction.OUTLET_SUSPENDED, AdminAuditAction.OUTLET_REINSTATED);
        assertThat(events).allSatisfy(e -> assertThat(e.getActorUserId()).isEqualTo(actor));
    }

    // ---------------------------------------------------------------- database-level protection

    @Test
    void updateIsRejectedAndTheRowIsUnchanged() {
        long actor = insertUser("ROLE_ADMIN");
        UUID id = jdbc.queryForObject(INSERT, UUID.class, actor, UUID.randomUUID());

        assertRejected("UPDATE", "update admin_audit_events set action = 'OUTLET_REINSTATED' where id = '" + id + "'");
        assertRejected("UPDATE", "update admin_audit_events set occurred_at = now() - interval '1 day'");

        assertThat(jdbc.queryForObject("select action from admin_audit_events where id = ?", String.class, id))
                .isEqualTo("OUTLET_SUSPENDED");
    }

    @Test
    void deleteIsRejectedAndTheRowStillExists() {
        long actor = insertUser("ROLE_ADMIN");
        UUID id = jdbc.queryForObject(INSERT, UUID.class, actor, UUID.randomUUID());

        assertRejected("DELETE", "delete from admin_audit_events where id = '" + id + "'");
        assertRejected("DELETE", "delete from admin_audit_events");

        assertThat(jdbc.queryForObject("select count(*) from admin_audit_events where id = ?", Integer.class, id))
                .isOne();
    }

    @Test
    void statementsMatchingNoRowsAreRejectedToo() {
        UUID none = UUID.randomUUID();
        assertRejected("UPDATE", "update admin_audit_events set action = action where id = '" + none + "'");
        assertRejected("DELETE", "delete from admin_audit_events where id = '" + none + "'");
    }

    @Test
    void truncateIsRejectedAndNoRowIsLost() {
        long actor = insertUser("ROLE_ADMIN");
        jdbc.queryForObject(INSERT, UUID.class, actor, UUID.randomUUID());
        long before = jdbc.queryForObject("select count(*) from admin_audit_events", Long.class);

        assertRejected("TRUNCATE", "truncate admin_audit_events");
        assertRejected("TRUNCATE", "truncate table admin_audit_events restart identity");

        assertThat(jdbc.queryForObject("select count(*) from admin_audit_events", Long.class)).isEqualTo(before);
    }

    @Test
    void triggersAreInstalledEnabledAndStatementLevel() {
        List<Map<String, Object>> triggers = jdbc.queryForList("select t.tgname, t.tgenabled::text as enabled,"
                + " pg_get_triggerdef(t.oid) as definition from pg_trigger t"
                + " where t.tgrelid = 'admin_audit_events'::regclass and not t.tgisinternal order by t.tgname");

        assertThat(triggers).extracting(t -> t.get("tgname")).containsExactly(
                "trg_admin_audit_events_reject_truncate", "trg_admin_audit_events_reject_update_delete");
        assertThat(triggers).allSatisfy(t -> {
            assertThat(t.get("enabled")).as("O = enabled in normal operation").isEqualTo("O");
            assertThat((String) t.get("definition")).contains("FOR EACH STATEMENT")
                    .contains("admin_audit_events_reject_modification()").doesNotContain("INSERT");
        });
    }

    // ---------------------------------------------------------------- application-level restriction

    @Test
    void repositoryExposesOnlyInsertAndTheFinder() {
        assertThat(Repository.class).isAssignableFrom(AdminAuditEventRepository.class);
        assertThat(CrudRepository.class.isAssignableFrom(AdminAuditEventRepository.class))
                .as("no inherited CRUD operations such as delete/deleteAll").isFalse();
        assertThat(Arrays.stream(AdminAuditEventRepository.class.getMethods()).map(Method::getName))
                .containsExactlyInAnyOrder("saveAndFlush", "findByTargetTypeAndTargetIdOrderByOccurredAtAscIdAsc");
    }

    // ---------------------------------------------------------------- same transaction as the action

    @Test
    void auditedActionAndItsEventCommitOrRollBackTogether() {
        long admin = insertUser("ROLE_ADMIN");
        UUID outlet = insertOutlet(insertUser("ROLE_VENDOR"));
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                "admin", null, AuthorityUtils.createAuthorityList("ROLE_ADMIN")));

        // The suspension and its event are written, then the surrounding transaction fails: both disappear.
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            outlets.suspend(admin, outlet, 0);
            assertThat(eventsFor(outlet)).as("visible inside the action's transaction").isOne();
            throw new IllegalStateException("fail after the audited action");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(statusOf(outlet)).isEqualTo("ACTIVE");
        assertThat(eventsFor(outlet)).isZero();

        // Committed normally: both are there, with the acting administrator.
        outlets.suspend(admin, outlet, 0);
        assertThat(statusOf(outlet)).isEqualTo("SUSPENDED");
        assertThat(repository.findByTargetTypeAndTargetIdOrderByOccurredAtAscIdAsc(AdminAuditTargetType.OUTLET, outlet))
                .singleElement().satisfies(e -> {
                    assertThat(e.getActorUserId()).isEqualTo(admin);
                    assertThat(e.getAction()).isEqualTo(AdminAuditAction.OUTLET_SUSPENDED);
                });
    }

    // ---------------------------------------------------------------- helpers

    /** Runs the statement in a transaction that is always rolled back and asserts the trigger rejected it. */
    private void assertRejected(String operation, String sql) {
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbc.execute(sql);
        })).satisfies(e -> {
            SQLException cause = sqlException(e);
            assertThat(cause.getSQLState()).as("raise_exception").isEqualTo("P0001");
            assertThat(cause.getMessage())
                    .contains("admin_audit_events is append-only: " + operation + " is not allowed");
        });
    }

    private static SQLException sqlException(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql) {
                return sql;
            }
        }
        throw new AssertionError("Expected the database to reject the statement, but got: " + e, e);
    }

    private long insertUser(String role) {
        return jdbc.queryForObject("insert into users (name, email, password, role) values ('Audit', ?,"
                + " 'not-a-real-hash', ?) returning id", Long.class, "append-" + UUID.randomUUID() + "@campus.test", role);
    }

    private UUID insertOutlet(long vendor) {
        return jdbc.queryForObject("insert into outlets (id, vendor_user_id, name, location, status, created_at,"
                + " updated_at) values (gen_random_uuid(), ?, ?, 'Gate', 'ACTIVE', now(), now()) returning id",
                UUID.class, vendor, "Audited " + UUID.randomUUID().toString().substring(0, 8));
    }

    private int eventsFor(UUID target) {
        return jdbc.queryForObject("select count(*) from admin_audit_events where target_id = ?", Integer.class, target);
    }

    private String statusOf(UUID outlet) {
        return jdbc.queryForObject("select status from outlets where id = ?", String.class, outlet);
    }
}
