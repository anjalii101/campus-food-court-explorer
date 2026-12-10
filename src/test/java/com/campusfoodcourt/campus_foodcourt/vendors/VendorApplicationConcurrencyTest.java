package com.campusfoodcourt.campus_foodcourt.vendors;

import com.campusfoodcourt.campus_foodcourt.entity.AccountStatus;
import com.campusfoodcourt.campus_foodcourt.exception.ConflictException;
import com.campusfoodcourt.campus_foodcourt.exception.ConflictException.Reason;
import com.campusfoodcourt.campus_foodcourt.exception.OperationNotPermittedException;
import com.campusfoodcourt.campus_foodcourt.service.AccountStatusService;
import com.campusfoodcourt.campus_foodcourt.support.AbstractIntegrationTest;
import com.campusfoodcourt.campus_foodcourt.support.PausingClock;
import com.campusfoodcourt.campus_foodcourt.vendors.dto.VendorApplicationRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Deterministic interleavings of vendor onboarding with itself and with account-status changes.
 * <p>
 * A {@link PausingClock} stops one chosen thread at its first clock read. In every operation here that read happens
 * only <b>after</b> the operation has taken its row locks: submission (applicant FOR SHARE), approval (applicant FOR
 * UPDATE, then application FOR UPDATE; the first read is the new outlet's timestamp), rejection (application FOR
 * UPDATE), deactivation (users row lock). The competing operation is then started and the test waits until PostgreSQL
 * reports a session waiting on a lock, so the blocking itself is proven rather than assumed. Embedded PostgreSQL only.
 */
class VendorApplicationConcurrencyTest extends AbstractIntegrationTest {

    private static final PausingClock CLOCK = new PausingClock();

    @TestBean
    private Clock clock;

    static Clock clock() {
        return CLOCK;
    }

    @Autowired
    private VendorApplicationService service;
    @Autowired
    private AccountStatusService accountStatusService;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate tx;
    @Autowired
    private DataSource dataSource;

    private ExecutorService pool;
    private long admin;
    private long otherAdmin;

    @BeforeEach
    void setUp() {
        pool = Executors.newFixedThreadPool(2);
        admin = insertUser("ROLE_ADMIN");
        otherAdmin = insertUser("ROLE_ADMIN");
    }

    @AfterEach
    void tearDown() {
        CLOCK.releaseAll();
        pool.shutdownNow();
    }

    // ---------------------------------------------------------------- submission vs submission

    @Test
    void concurrentDuplicateSubmissionsCreateExactlyOneApplication() throws Exception {
        long student = insertUser("ROLE_USER");

        PausingClock.Pause pause = CLOCK.newPause();
        // The first submission has passed every check (no pending application yet) and is paused before its INSERT.
        Future<?> first = pool.submit(as(student, "ROLE_USER", pause, () -> service.submit(student, request("One"))));
        pause.awaitReached();

        // The second one passes the same checks, inserts and commits.
        pool.submit(as(student, "ROLE_USER", null, () -> service.submit(student, request("Two"))))
                .get(30, TimeUnit.SECONDS);

        pause.release();
        assertThatThrownBy(() -> first.get(30, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause().isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).reason()).isEqualTo(Reason.DUPLICATE_APPLICATION));
        assertThat(applicationsOf(student)).as("the partial unique index caught the late duplicate").isOne();
    }

    // ---------------------------------------------------------------- approval vs approval

    @Test
    void twoAdminsApprovingTheSameApplicationProduceOneOutletAndOneAuditEvent() throws Exception {
        long student = insertUser("ROLE_USER");
        UUID id = submitAs(student, "Double");

        PausingClock.Pause pause = CLOCK.newPause();
        Future<?> first = pool.submit(as(admin, "ROLE_ADMIN", pause, () -> service.approve(admin, id, 0)));
        pause.awaitReached(); // holds the applicant and application locks, about to create the outlet

        Future<?> second = pool.submit(as(otherAdmin, "ROLE_ADMIN", null, () -> service.approve(otherAdmin, id, 0)));
        PausingClock.awaitWaitingOnLock(jdbc);
        assertThat(second.isDone()).isFalse();

        pause.release();
        first.get(30, TimeUnit.SECONDS);
        assertConflict(second);

        assertThat(statusOf(id)).isEqualTo("APPROVED");
        assertThat(outletsOf(student)).isOne();
        assertThat(roleOf(student)).isEqualTo("ROLE_VENDOR");
        assertThat(jdbc.queryForObject("select actor_user_id from admin_audit_events where target_id = ?", Long.class,
                id)).isEqualTo(admin);
    }

    // ---------------------------------------------------------------- approval vs rejection

    @Test
    void rejectionWaitingForAnInFlightApprovalFindsItApproved() throws Exception {
        long student = insertUser("ROLE_USER");
        UUID id = submitAs(student, "ApproveFirst");

        PausingClock.Pause pause = CLOCK.newPause();
        Future<?> approval = pool.submit(as(admin, "ROLE_ADMIN", pause, () -> service.approve(admin, id, 0)));
        pause.awaitReached();

        Future<?> rejection = pool.submit(as(otherAdmin, "ROLE_ADMIN", null,
                () -> service.reject(otherAdmin, id, 0, "Rejected concurrently")));
        PausingClock.awaitWaitingOnLock(jdbc);

        pause.release();
        approval.get(30, TimeUnit.SECONDS);
        assertConflict(rejection);
        assertThat(statusOf(id)).isEqualTo("APPROVED");
        assertThat(roleOf(student)).isEqualTo("ROLE_VENDOR");
    }

    @Test
    void approvalWaitingForAnInFlightRejectionFindsItRejectedAndChangesNothing() throws Exception {
        long student = insertUser("ROLE_USER");
        UUID id = submitAs(student, "RejectFirst");

        PausingClock.Pause pause = CLOCK.newPause();
        Future<?> rejection = pool.submit(as(otherAdmin, "ROLE_ADMIN", pause,
                () -> service.reject(otherAdmin, id, 0, "Rejected before approval")));
        pause.awaitReached(); // holds the application lock

        Future<?> approval = pool.submit(as(admin, "ROLE_ADMIN", null, () -> service.approve(admin, id, 0)));
        PausingClock.awaitWaitingOnLock(jdbc); // took the applicant lock, waits for the application lock

        pause.release();
        rejection.get(30, TimeUnit.SECONDS);
        assertConflict(approval);
        assertThat(statusOf(id)).isEqualTo("REJECTED");
        assertThat(outletsOf(student)).as("approval rolled back: no outlet").isZero();
        assertThat(roleOf(student)).isEqualTo("ROLE_USER");
    }

    // ---------------------------------------------------------------- approval vs account status

    @Test
    void approvalWaitingForAnInFlightDeactivationIsRefused() throws Exception {
        long student = insertUser("ROLE_USER");
        UUID id = submitAs(student, "Deactivated");

        PausingClock.Pause pause = CLOCK.newPause();
        Future<?> deactivation = pool.submit(as(admin, "ROLE_ADMIN", pause, () -> {
            accountStatusService.changeStatus(student, AccountStatus.DEACTIVATED);
            return null;
        }));
        pause.awaitReached(); // users row updated (locked), tokens not yet revoked

        Future<?> approval = pool.submit(as(admin, "ROLE_ADMIN", null, () -> service.approve(admin, id, 0)));
        PausingClock.awaitWaitingOnLock(jdbc);
        assertThat(approval.isDone()).isFalse();

        pause.release();
        deactivation.get(30, TimeUnit.SECONDS);
        assertConflict(approval, Reason.APPLICANT_NOT_ACTIVE);
        assertThat(statusOf(id)).isEqualTo("PENDING");
        assertThat(outletsOf(student)).isZero();
        assertThat(roleOf(student)).isEqualTo("ROLE_USER");
    }

    @Test
    void approvalWaitingForAnUncommittedSuspensionIsRefused() throws Exception {
        long student = insertUser("ROLE_USER");
        UUID id = submitAs(student, "Suspended");

        // Suspension reads no clock, so hold its transaction open explicitly after the status UPDATE.
        CountDownLatch suspended = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        Future<?> suspension = pool.submit(() -> tx.executeWithoutResult(s -> {
            accountStatusService.changeStatus(student, AccountStatus.SUSPENDED);
            suspended.countDown();
            await(commit);
        }));
        assertThat(suspended.await(20, TimeUnit.SECONDS)).isTrue();

        Future<?> approval = pool.submit(as(admin, "ROLE_ADMIN", null, () -> service.approve(admin, id, 0)));
        PausingClock.awaitWaitingOnLock(jdbc);

        commit.countDown();
        suspension.get(30, TimeUnit.SECONDS);
        assertConflict(approval, Reason.APPLICANT_NOT_ACTIVE);
        assertThat(statusOf(id)).isEqualTo("PENDING");
        assertThat(roleOf(student)).isEqualTo("ROLE_USER");
    }

    @Test
    void suspensionWaitingForAnInFlightApprovalAppliesAfterIt() throws Exception {
        long student = insertUser("ROLE_USER");
        UUID id = submitAs(student, "ApprovedThenSuspended");

        PausingClock.Pause pause = CLOCK.newPause();
        Future<?> approval = pool.submit(as(admin, "ROLE_ADMIN", pause, () -> service.approve(admin, id, 0)));
        pause.awaitReached(); // holds the applicant FOR UPDATE

        Future<?> suspension = pool.submit(() -> accountStatusService.changeStatus(student, AccountStatus.SUSPENDED));
        PausingClock.awaitWaitingOnLock(jdbc);
        assertThat(suspension.isDone()).isFalse();

        pause.release();
        approval.get(30, TimeUnit.SECONDS);
        suspension.get(30, TimeUnit.SECONDS);
        // Account and outlet status stay independent: the vendor is suspended, the outlet itself stays ACTIVE (and is
        // hidden from public discovery because its owner is not ACTIVE).
        assertThat(roleOf(student)).isEqualTo("ROLE_VENDOR");
        assertThat(jdbc.queryForObject("select account_status from users where id = ?", String.class, student))
                .isEqualTo("SUSPENDED");
        assertThat(jdbc.queryForObject("select status from outlets where vendor_user_id = ?", String.class, student))
                .isEqualTo("ACTIVE");
    }

    // ---------------------------------------------------------------- submission vs approval

    @Test
    void submissionWaitingForAnApprovalOfTheSameUserSeesTheVendorRole() throws Exception {
        long student = insertUser("ROLE_USER");
        UUID id = submitAs(student, "Promoted");

        PausingClock.Pause pause = CLOCK.newPause();
        Future<?> approval = pool.submit(as(admin, "ROLE_ADMIN", pause, () -> service.approve(admin, id, 0)));
        pause.awaitReached();

        Future<?> submission = pool.submit(as(student, "ROLE_USER", null,
                () -> service.submit(student, request("Too late"))));
        PausingClock.awaitWaitingOnLock(jdbc); // FOR SHARE waits for the approval's FOR UPDATE

        pause.release();
        approval.get(30, TimeUnit.SECONDS);
        assertThatThrownBy(() -> submission.get(30, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(OperationNotPermittedException.class);
        assertThat(applicationsOf(student)).isOne();
    }

    // ---------------------------------------------------------------- competing outlet names

    @Test
    void approvalWaitsForAnUncommittedOutletWithTheSameNameAndFailsWhenItCommits() throws Exception {
        long student = insertUser("ROLE_USER");
        String name = "Contested " + UUID.randomUUID().toString().substring(0, 8);
        UUID id = submitAs(student, name);
        long otherVendor = insertUser("ROLE_VENDOR");

        // Another transaction has inserted an outlet with the same name (different case) but not committed yet.
        Connection competing = DataSourceUtils.getConnection(dataSource);
        try {
            competing.setAutoCommit(false);
            try (PreparedStatement insert = competing.prepareStatement("insert into outlets (id, vendor_user_id, name,"
                    + " location, status, created_at, updated_at) values (gen_random_uuid(), ?, ?, 'Gate', 'ACTIVE',"
                    + " now(), now())")) {
                insert.setLong(1, otherVendor);
                insert.setString(2, name.toUpperCase());
                insert.executeUpdate();
            }

            Future<?> approval = pool.submit(as(admin, "ROLE_ADMIN", null, () -> service.approve(admin, id, 0)));
            PausingClock.awaitWaitingOnLock(jdbc); // the unique index makes the INSERT wait for the competitor

            competing.commit();
            assertConflict(approval, Reason.OUTLET_NAME_TAKEN);
        } finally {
            competing.setAutoCommit(true);
            DataSourceUtils.releaseConnection(competing, dataSource);
        }
        assertThat(statusOf(id)).isEqualTo("PENDING");
        assertThat(roleOf(student)).isEqualTo("ROLE_USER");
        assertThat(outletsOf(student)).isZero();
    }

    @Test
    void twoApplicationsWithTheSameNameCannotBothBeApproved() throws Exception {
        String name = "Twin " + UUID.randomUUID().toString().substring(0, 8);
        long first = insertUser("ROLE_USER");
        long second = insertUser("ROLE_USER");
        UUID firstId = submitAs(first, name);
        UUID secondId = submitAs(second, name.toLowerCase());

        PausingClock.Pause pause = CLOCK.newPause();
        Future<?> late = pool.submit(as(admin, "ROLE_ADMIN", pause, () -> service.approve(admin, firstId, 0)));
        pause.awaitReached(); // passed every check, about to insert its outlet

        pool.submit(as(otherAdmin, "ROLE_ADMIN", null, () -> service.approve(otherAdmin, secondId, 0)))
                .get(30, TimeUnit.SECONDS); // different applicant: not blocked, commits its outlet

        pause.release();
        assertConflict(late, Reason.OUTLET_NAME_TAKEN);
        assertThat(statusOf(firstId)).isEqualTo("PENDING");
        assertThat(statusOf(secondId)).isEqualTo("APPROVED");
        assertThat(roleOf(first)).isEqualTo("ROLE_USER");
    }

    // ---------------------------------------------------------------- an outlet appears for the applicant mid-approval

    @Test
    void outletCreatedForTheApplicantAfterThePreCheckIsCaughtByTheUniqueOwnerConstraint() throws Exception {
        long student = insertUser("ROLE_USER");
        UUID id = submitAs(student, "Owner race");

        PausingClock.Pause pause = CLOCK.newPause();
        Future<?> approval = pool.submit(as(admin, "ROLE_ADMIN", pause, () -> service.approve(admin, id, 0)));
        pause.awaitReached(); // passed every check incl. "no outlet yet"; paused before inserting its outlet

        // Meanwhile an outlet for the same user is committed. The approval holds the applicant's row with
        // FOR NO KEY UPDATE, which does not block this foreign-key check, so the insert completes immediately.
        UUID competing = pool.submit(() -> jdbc.queryForObject("insert into outlets (id, vendor_user_id, name,"
                + " location, status, created_at, updated_at) values (gen_random_uuid(), ?, ?, 'Gate', 'ACTIVE',"
                + " now(), now()) returning id", UUID.class, student,
                "Competing " + UUID.randomUUID().toString().substring(0, 8))).get(20, TimeUnit.SECONDS);

        pause.release();
        assertConflict(approval, Reason.VENDOR_ALREADY_HAS_OUTLET); // uk_outlets_vendor_user_id, mapped to 409
        assertThat(statusOf(id)).isEqualTo("PENDING");
        assertThat(roleOf(student)).isEqualTo("ROLE_USER");
        assertThat(jdbc.queryForList("select id from outlets where vendor_user_id = ?", UUID.class, student))
                .containsExactly(competing);
        assertThat(jdbc.queryForObject("select count(*) from admin_audit_events where target_id = ?", Integer.class,
                id)).isZero();
    }

    // ---------------------------------------------------------------- helpers

    private long insertUser(String role) {
        return jdbc.queryForObject("insert into users (name, email, password, role) values ('Concurrency', ?,"
                + " 'not-a-real-hash', ?) returning id", Long.class, "vendor-" + UUID.randomUUID() + "@campus.test", role);
    }

    private UUID submitAs(long student, String name) throws Exception {
        return pool.submit(as(student, "ROLE_USER", null, () -> service.submit(student, request(name)).id()))
                .get(30, TimeUnit.SECONDS);
    }

    private static VendorApplicationRequest request(String name) {
        return new VendorApplicationRequest(name, null, "Library Lawn", null, null);
    }

    /** Runs the task on a worker thread authenticated with the given role (the services use method security). */
    private static <T> Callable<T> as(long userId, String role, PausingClock.Pause pause, Callable<T> task) {
        return () -> {
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    "user-" + userId, null, AuthorityUtils.createAuthorityList(role)));
            try {
                if (pause != null) {
                    pause.bindToCurrentThread();
                }
                return task.call();
            } finally {
                SecurityContextHolder.clearContext();
            }
        };
    }

    private static void assertConflict(Future<?> future) {
        assertThatThrownBy(() -> future.get(30, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(ConflictException.class);
    }

    private static void assertConflict(Future<?> future, Reason reason) {
        assertThatThrownBy(() -> future.get(30, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause().isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).reason()).isEqualTo(reason));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new AssertionError("latch was never released");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private String statusOf(UUID id) {
        return jdbc.queryForObject("select status from vendor_applications where id = ?", String.class, id);
    }

    private String roleOf(long userId) {
        return jdbc.queryForObject("select role from users where id = ?", String.class, userId);
    }

    private int outletsOf(long userId) {
        return jdbc.queryForObject("select count(*) from outlets where vendor_user_id = ?", Integer.class, userId);
    }

    private int applicationsOf(long userId) {
        return jdbc.queryForObject("select count(*) from vendor_applications where applicant_user_id = ?",
                Integer.class, userId);
    }
}
