package com.campusfoodcourt.campus_foodcourt.outlets;

import com.campusfoodcourt.campus_foodcourt.support.AbstractVendorApiTest;
import com.campusfoodcourt.campus_foodcourt.support.PausingClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The race the service's version pre-check cannot catch: two requests carry the same, current version, both pass the
 * check, and only then write. JPA {@code @Version} ({@code UPDATE ... WHERE id = ? AND version = ?}) must reject the
 * second write, and the API must answer it with 409 STALE_VERSION, not 500, without writing anything for the loser.
 * <p>
 * Deterministic: request A is paused at its first clock read inside the {@link Outlet} entity, i.e. in the entity's
 * mutation method, which runs after the service's version check and before anything is flushed. Request B then runs
 * to completion and commits; A is released and its UPDATE matches no row. Embedded PostgreSQL only.
 */
class OutletOptimisticLockingRaceTest extends AbstractVendorApiTest {

    private static final PausingClock CLOCK = new PausingClock();

    @TestBean
    private Clock clock;

    static Clock clock() {
        return CLOCK;
    }

    private ExecutorService pool;

    @BeforeEach
    void startPool() {
        pool = Executors.newSingleThreadExecutor();
    }

    @AfterEach
    void stopPool() {
        CLOCK.releaseAll();
        pool.shutdownNow();
    }

    @Test
    void concurrentVendorEditsWithTheSameVersionLetExactlyOneWin() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        String nameA = uniqueName("Writer A");
        String nameB = uniqueName("Writer B");

        PausingClock.Pause pause = CLOCK.newPauseWhenCalledFrom(Outlet.class);
        Future<MvcResult> first = pool.submit(() -> {
            pause.bindToCurrentThread();
            return putAs(vendor.account(), "/api/v1/vendor/outlet", details(0, nameA)).andReturn();
        });
        pause.awaitReached(); // A has passed the version check (version 0 is current) and has written nothing yet

        MvcResult second = putAs(vendor.account(), "/api/v1/vendor/outlet", details(0, nameB)).andReturn();
        assertThat(second.getResponse().getStatus()).isEqualTo(200);
        assertThat(outletVersion(vendor.outletId())).isOne();

        pause.release();
        MvcResult loser = first.get(30, TimeUnit.SECONDS);
        assertThat(loser.getResponse().getStatus()).as(loser.getResponse().getContentAsString()).isEqualTo(409);
        assertThat(body(loser).path("code").asText()).isEqualTo("STALE_VERSION");
        assertThat(loser.getResponse().getContentAsString()).doesNotContainIgnoringCase("hibernate")
                .doesNotContainIgnoringCase("StaleObject").doesNotContain("Outlet#");

        assertThat(jdbc.queryForObject("select name from outlets where id = ?", String.class, vendor.outletId()))
                .as("only the winner's change exists").isEqualTo(nameB);
        assertThat(outletVersion(vendor.outletId())).isOne();
    }

    @Test
    void concurrentSuspensionsAuditOnlyTheWinner() throws Exception {
        Account adminA = newAdmin();
        Account adminB = newAdmin();
        Vendor vendor = newVendor(adminA);
        String suspend = "/api/v1/admin/outlets/{id}/suspend";

        PausingClock.Pause pause = CLOCK.newPauseWhenCalledFrom(Outlet.class);
        Future<MvcResult> first = pool.submit(() -> {
            pause.bindToCurrentThread();
            return postAs(adminA, suspend, Map.of("version", 0), vendor.outletId()).andReturn();
        });
        pause.awaitReached(); // A: version and state checks passed (ACTIVE, version 0), nothing written

        MvcResult second = postAs(adminB, suspend, Map.of("version", 0), vendor.outletId()).andReturn();
        assertThat(second.getResponse().getStatus()).isEqualTo(200);

        pause.release();
        MvcResult loser = first.get(30, TimeUnit.SECONDS);
        assertThat(loser.getResponse().getStatus()).as(loser.getResponse().getContentAsString()).isEqualTo(409);
        assertThat(body(loser).path("code").asText()).isEqualTo("STALE_VERSION");

        List<Map<String, Object>> events = auditEvents(vendor.outletId());
        assertThat(events).as("the losing suspension left no audit event").singleElement()
                .satisfies(e -> assertThat(e).containsEntry("actor_user_id", adminB.id())
                        .containsEntry("action", "OUTLET_SUSPENDED"));
        assertThat(jdbc.queryForObject("select status from outlets where id = ?", String.class, vendor.outletId()))
                .isEqualTo("SUSPENDED");
        assertThat(outletVersion(vendor.outletId())).isOne();
    }

    private static Map<String, Object> details(long version, String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("version", version);
        body.put("name", name);
        body.put("location", "Main Gate");
        return body;
    }
}
