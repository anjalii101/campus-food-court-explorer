package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.support.AbstractMenuApiTest;
import com.campusfoodcourt.campus_foodcourt.support.PausingClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MvcResult;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Concurrent menu changes. Where an order of events matters it is forced, not left to timing: one request is paused
 * at its first clock read inside the code under test ({@link PausingClock}), and a second request is shown to be
 * blocked on a database lock ({@link PausingClock#awaitWaitingOnLock}) before the first is released.
 * Embedded PostgreSQL only.
 */
class MenuConcurrencyTest extends AbstractMenuApiTest {

    private static final PausingClock CLOCK = new PausingClock();

    @TestBean
    private Clock clock;

    static Clock clock() {
        return CLOCK;
    }

    private ExecutorService pool;

    @BeforeEach
    void startPool() {
        pool = Executors.newFixedThreadPool(8);
    }

    @AfterEach
    void stopPool() {
        CLOCK.releaseAll();
        pool.shutdownNow();
    }

    /** The race a version pre-check cannot catch: both requests pass the check, JPA @Version rejects the second. */
    @Test
    void concurrentEditsWithTheSameVersionLetExactlyOneWin() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID dish = id(dish(vendor.account(), "Racing Dosa", 5_000));

        PausingClock.Pause pause = CLOCK.newPauseWhenCalledFrom(Dish.class);
        Future<MvcResult> first = pool.submit(() -> {
            pause.bindToCurrentThread();
            return putAs(vendor.account(), DISH, dishUpdate(0, "Writer A", 5_000, null), dish).andReturn();
        });
        pause.awaitReached(); // A passed the version check (0 is current) and has written nothing yet

        MvcResult second = putAs(vendor.account(), DISH, dishUpdate(0, "Writer B", 6_000, null), dish).andReturn();
        assertThat(second.getResponse().getStatus()).isEqualTo(200);

        pause.release();
        MvcResult loser = first.get(30, TimeUnit.SECONDS);
        assertThat(loser.getResponse().getStatus()).as(loser.getResponse().getContentAsString()).isEqualTo(409);
        assertThat(body(loser).path("code").asText()).isEqualTo("STALE_VERSION");
        assertThat(loser.getResponse().getContentAsString()).doesNotContainIgnoringCase("hibernate")
                .doesNotContain("Dish#");
        assertThat(jdbc.queryForMap("select name, price_paise, version from dishes where id = ?", dish))
                .containsEntry("name", "Writer B").containsEntry("price_paise", 6_000L).containsEntry("version", 1L);
    }

    /** Whatever the interleaving, the unique index lets exactly one creation of a name succeed; the rest get 409. */
    @Test
    void concurrentCreationsOfTheSameNameCreateExactlyOneDish() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        String name = uniqueName("Popular");
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcResult>> requests = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            requests.add(pool.submit(() -> {
                start.await();
                return createDish(vendor.account(), dishBody(name, 3_000)).andReturn();
            }));
        }
        start.countDown();

        List<Integer> statuses = new ArrayList<>();
        for (Future<MvcResult> request : requests) {
            MvcResult result = request.get(30, TimeUnit.SECONDS);
            statuses.add(result.getResponse().getStatus());
            if (result.getResponse().getStatus() == 409) {
                assertThat(body(result).path("code").asText()).isEqualTo("DISH_NAME_TAKEN");
            }
        }
        assertThat(statuses).containsOnly(201, 409).containsOnlyOnce(201);
        assertThat(jdbc.queryForObject("select count(*) from dishes where outlet_id = ? and deleted_at is null",
                Long.class, vendor.outletId())).isOne();
    }

    /**
     * Deleting a category while a dish is being moved into it. The delete holds the category's row lock; the move's
     * category lookup ({@code FOR KEY SHARE}, before the dish is written) must wait for it and then finds the category
     * gone (404), so no dish is ever left referencing a deleted category, and the move changes nothing.
     */
    @Test
    void aDishCannotBeMovedIntoACategoryThatIsBeingDeleted() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID category = id(category(vendor.account(), "Vanishing", 0));
        UUID dish = id(dish(vendor.account(), "Mover", 4_000));

        PausingClock.Pause pause = CLOCK.newPauseWhenCalledFrom(MenuCategoryService.class);
        Future<MvcResult> deletion = pool.submit(() -> {
            pause.bindToCurrentThread();
            return deleteAs(vendor.account(), CATEGORY, 0, category).andReturn();
        });
        pause.awaitReached(); // the delete holds the category lock, nothing changed yet

        Future<MvcResult> move = pool.submit(() ->
                putAs(vendor.account(), DISH, dishUpdate(0, "Mover", 4_000, category), dish).andReturn());
        PausingClock.awaitWaitingOnLock(jdbc); // the move waits for the category lock
        assertWaitingAtCategoryLookup(); // category first: the dish row is not locked yet

        pause.release();
        assertThat(deletion.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(204);
        MvcResult moved = move.get(30, TimeUnit.SECONDS);
        assertThat(moved.getResponse().getStatus()).as(moved.getResponse().getContentAsString()).isEqualTo(404);
        assertThat(moved.getResponse().getContentAsString()).doesNotContain("fk_dishes_category");

        assertThat(jdbc.queryForObject("select count(*) from menu_categories where id = ?", Long.class, category))
                .isZero();
        assertThat(dishCategory(dish)).isNull();
        assertThat(dishVersion(dish)).as("the failed move rolled back").isZero();
    }

    /** Same race as above for a new dish: its category lookup waits, then finds nothing (404); nothing is created. */
    @Test
    void aDishCannotBeCreatedInACategoryThatIsBeingDeleted() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID category = id(category(vendor.account(), "Vanishing", 0));
        String name = uniqueName("Latecomer");

        PausingClock.Pause pause = CLOCK.newPauseWhenCalledFrom(MenuCategoryService.class);
        Future<MvcResult> deletion = pool.submit(() -> {
            pause.bindToCurrentThread();
            return deleteAs(vendor.account(), CATEGORY, 0, category).andReturn();
        });
        pause.awaitReached(); // the delete holds the category lock

        Map<String, Object> body = dishBody(name, 4_000);
        body.put("categoryId", category);
        Future<MvcResult> creation = pool.submit(() -> createDish(vendor.account(), body).andReturn());
        PausingClock.awaitWaitingOnLock(jdbc); // the creation waits for the category lock
        assertWaitingAtCategoryLookup();

        pause.release();
        assertThat(deletion.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(204);
        MvcResult created = creation.get(30, TimeUnit.SECONDS);
        assertThat(created.getResponse().getStatus()).as(created.getResponse().getContentAsString()).isEqualTo(404);
        assertThat(created.getResponse().getContentAsString()).doesNotContain("fk_dishes_category");
        assertThat(jdbc.queryForObject("select count(*) from dishes where outlet_id = ? and name = ?", Long.class,
                vendor.outletId(), name)).isZero();
    }

    /**
     * The opposite order: a move into the category has written (and holds {@code FOR KEY SHARE} on the category) but
     * not committed when the delete starts. The delete's {@code FOR UPDATE} waits for it, then clears that dish too.
     * The move is a raw SQL transaction so it can be held open after its UPDATE; it is the same statement shape as
     * the API's dish update.
     */
    @Test
    void aCategoryDeleteWaitsForAnEarlierMoveAndThenUncategorisesThatDish() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID category = id(category(vendor.account(), "Arriving", 0));
        UUID dish = id(dish(vendor.account(), "Early Mover", 4_000));

        Future<MvcResult> deletion;
        try (Connection move = Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
            move.setAutoCommit(false);
            try (PreparedStatement update = move.prepareStatement(
                    "update dishes set category_id = ?, version = version + 1 where id = ?")) {
                update.setObject(1, category);
                update.setObject(2, dish);
                assertThat(update.executeUpdate()).isOne();
            }

            deletion = pool.submit(() -> deleteAs(vendor.account(), CATEGORY, 0, category).andReturn());
            PausingClock.awaitWaitingOnLock(jdbc); // the delete's FOR UPDATE waits for the move's FOR KEY SHARE
            assertThat(deletion.isDone()).isFalse();

            move.commit();
            move.setAutoCommit(true);
        }

        MvcResult deleted = deletion.get(30, TimeUnit.SECONDS);
        assertThat(deleted.getResponse().getStatus()).as(deleted.getResponse().getContentAsString()).isEqualTo(204);
        assertThat(jdbc.queryForObject("select count(*) from menu_categories where id = ?", Long.class, category))
                .isZero();
        assertThat(dishCategory(dish)).as("the committed move was cleared by the delete").isNull();
        assertThat(dishVersion(dish)).as("moved (1), then uncategorised (2)").isEqualTo(2L);
    }

    /**
     * Renaming a category while it is being deleted: the rename's UPDATE waits for the delete's lock, then matches no
     * row, which is reported like any lost version race (409 STALE_VERSION), not a 500 or a 404.
     */
    @Test
    void renamingACategoryThatIsBeingDeletedIsAStaleVersion() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID category = id(category(vendor.account(), "Doomed", 0));

        PausingClock.Pause pause = CLOCK.newPauseWhenCalledFrom(MenuCategoryService.class);
        Future<MvcResult> deletion = pool.submit(() -> {
            pause.bindToCurrentThread();
            return deleteAs(vendor.account(), CATEGORY, 0, category).andReturn();
        });
        pause.awaitReached(); // the delete holds FOR UPDATE on the category

        Map<String, Object> rename = new HashMap<>();
        rename.put("version", 0);
        rename.put("name", "Renamed");
        rename.put("displayOrder", 0);
        Future<MvcResult> renaming = pool.submit(() -> putAs(vendor.account(), CATEGORY, rename, category).andReturn());
        PausingClock.awaitWaitingOnLock(jdbc); // the rename passed its version check and waits in its UPDATE

        pause.release();
        assertThat(deletion.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(204);
        MvcResult renamed = renaming.get(30, TimeUnit.SECONDS);
        assertThat(renamed.getResponse().getStatus()).as(renamed.getResponse().getContentAsString()).isEqualTo(409);
        assertThat(body(renamed).path("code").asText()).isEqualTo("STALE_VERSION");
        assertThat(jdbc.queryForObject("select count(*) from menu_categories where id = ?", Long.class, category))
                .isZero();
    }

    /**
     * The interleaving that deadlocked before category-first locking: delete X and delete Y hold their categories,
     * while dish D (in X) moves to Y and dish E (in Y) moves to X. Previously each move locked its dish and then waited
     * for the other category in its foreign-key check, and each delete then waited for the other move's dish: a
     * four-way cycle. Now each move waits at its category lookup without holding its dish, so both deletes complete
     * and both moves get a clean 404.
     */
    @Test
    void crossingCategoryDeletesAndDishMovesDoNotDeadlock() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID x = id(category(vendor.account(), "Section X", 0));
        UUID y = id(category(vendor.account(), "Section Y", 0));
        String nameD = uniqueName("Dish D");
        String nameE = uniqueName("Dish E");
        UUID d = id(dish(vendor.account(), inCategory(dishBody(nameD, 4_000), x)));
        UUID e = id(dish(vendor.account(), inCategory(dishBody(nameE, 4_000), y)));

        PausingClock.Pause holdX = CLOCK.newPauseWhenCalledFrom(MenuCategoryService.class);
        Future<MvcResult> deleteX = pool.submit(() -> {
            holdX.bindToCurrentThread();
            return deleteAs(vendor.account(), CATEGORY, 0, x).andReturn();
        });
        holdX.awaitReached(); // delete X holds X FOR UPDATE
        PausingClock.Pause holdY = CLOCK.addPauseWhenCalledFrom(MenuCategoryService.class);
        Future<MvcResult> deleteY = pool.submit(() -> {
            holdY.bindToCurrentThread();
            return deleteAs(vendor.account(), CATEGORY, 0, y).andReturn();
        });
        holdY.awaitReached(); // delete Y holds Y FOR UPDATE

        Future<MvcResult> moveD = pool.submit(() ->
                putAs(vendor.account(), DISH, dishUpdate(0, nameD, 4_000, y), d).andReturn());
        Future<MvcResult> moveE = pool.submit(() ->
                putAs(vendor.account(), DISH, dishUpdate(0, nameE, 4_000, x), e).andReturn());
        awaitLockWaiters(2);
        assertThat(waitingStatements()).as("both moves wait at their category lookup, holding no dish lock")
                .hasSize(2).allSatisfy(MenuConcurrencyTest::assertIsCategoryLookup);

        holdX.release();
        assertStatus(deleteX, 204);
        assertStatus(moveE, 404);
        holdY.release();
        assertStatus(deleteY, 204);
        assertStatus(moveD, 404);

        assertThat(jdbc.queryForObject("select count(*) from menu_categories where id in (?, ?)", Long.class, x, y))
                .isZero();
        assertThat(dishCategory(d)).isNull();
        assertThat(dishCategory(e)).isNull();
    }

    /**
     * Defensive mapping: a genuine PostgreSQL deadlock (SQLSTATE 40P01) is answered 409 CONCURRENT_UPDATE, and the
     * aborted request changed nothing. No API path can form a cycle any more, so the second participant is a raw SQL
     * transaction taking locks in the opposite order: dish first, then the category. Its own deadlock_timeout is
     * raised so PostgreSQL's check runs in the API request's session first and aborts that one, deterministically.
     */
    @Test
    void aGenuineDeadlockIsAnsweredWithConcurrentUpdate() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID category = id(category(vendor.account(), "Contested", 0));
        UUID dish = id(dish(vendor.account(), inCategory(dishBody(uniqueName("Contested dish"), 4_000), category)));

        try (Connection other = Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
            other.setAutoCommit(false);
            try (Statement settings = other.createStatement()) {
                settings.execute("set local deadlock_timeout = '60s'");
            }
            try (PreparedStatement lockDish = other.prepareStatement(
                    "update dishes set description = description where id = ?")) {
                lockDish.setObject(1, dish);
                assertThat(lockDish.executeUpdate()).isOne();
            }

            Future<MvcResult> deletion = pool.submit(() -> deleteAs(vendor.account(), CATEGORY, 0, category).andReturn());
            PausingClock.awaitWaitingOnLock(jdbc); // the delete holds the category and waits for the dish row

            Future<Boolean> crossing = pool.submit(() -> {
                try (PreparedStatement lockCategory = other.prepareStatement(
                        "select id from menu_categories where id = ? for key share")) {
                    lockCategory.setObject(1, category);
                    try (ResultSet row = lockCategory.executeQuery()) {
                        return row.next();
                    }
                }
            });

            MvcResult deleted = deletion.get(30, TimeUnit.SECONDS);
            String content = deleted.getResponse().getContentAsString();
            assertThat(deleted.getResponse().getStatus()).as(content).isEqualTo(409);
            assertThat(body(deleted).path("code").asText()).isEqualTo("CONCURRENT_UPDATE");
            assertThat(content).doesNotContainIgnoringCase("deadlock").doesNotContain("40P01")
                    .doesNotContain("menu_categories").doesNotContainIgnoringCase("hibernate");
            assertThat(crossing.get(30, TimeUnit.SECONDS)).as("the survivor proceeds once the victim rolled back")
                    .isTrue();
            other.rollback();
            other.setAutoCommit(true);
        }

        assertThat(jdbc.queryForObject("select count(*) from menu_categories where id = ?", Long.class, category))
                .as("the aborted delete changed nothing").isOne();
        assertThat(dishCategory(dish)).isEqualTo(category);
        assertThat(dishVersion(dish)).isZero();
    }

    /** Two creations racing for the last free slot: the outlet lock serialises them, so the limit holds. */
    @Test
    void theCategoryLimitHoldsUnderConcurrentCreation() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        for (int i = 0; i < MenuCategory.MAX_PER_OUTLET - 1; i++) {
            createCategory(vendor.account(), "Section " + i, 0).andReturn();
        }

        PausingClock.Pause pause = CLOCK.newPauseWhenCalledFrom(MenuCategory.class);
        Future<MvcResult> first = pool.submit(() -> {
            pause.bindToCurrentThread();
            return createCategory(vendor.account(), "Last A", 0).andReturn();
        });
        pause.awaitReached(); // A holds the outlet lock and has counted 49

        Future<MvcResult> second = pool.submit(() -> createCategory(vendor.account(), "Last B", 0).andReturn());
        PausingClock.awaitWaitingOnLock(jdbc); // B waits for the outlet lock instead of counting 49 as well

        pause.release();
        assertThat(first.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(201);
        MvcResult loser = second.get(30, TimeUnit.SECONDS);
        assertThat(loser.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(loser).path("code").asText()).isEqualTo("CATEGORY_LIMIT_REACHED");
        assertThat(jdbc.queryForObject("select count(*) from menu_categories where outlet_id = ?", Long.class,
                vendor.outletId())).isEqualTo(MenuCategory.MAX_PER_OUTLET);
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, Object> inCategory(Map<String, Object> body, UUID categoryId) {
        body.put("categoryId", categoryId);
        return body;
    }

    private static void assertStatus(Future<MvcResult> request, int expected) throws Exception {
        MvcResult result = request.get(30, TimeUnit.SECONDS);
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(expected);
    }

    /** SQL of the test database's sessions currently blocked on a lock. */
    private List<String> waitingStatements() {
        return jdbc.queryForList("select query from pg_stat_activity where datname = current_database()"
                + " and wait_event_type = 'Lock'", String.class);
    }

    private static void assertIsCategoryLookup(String sql) {
        assertThat(sql.toLowerCase(Locale.ROOT)).contains("from menu_categories").contains("for key share");
    }

    /** The one blocked statement is the explicit category lookup, i.e. the dish row was not locked first. */
    private void assertWaitingAtCategoryLookup() {
        assertThat(waitingStatements()).singleElement().satisfies(MenuConcurrencyTest::assertIsCategoryLookup);
    }

    private void awaitLockWaiters(int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (waitingStatements().size() >= expected) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Expected " + expected + " operations waiting on a database lock, but saw "
                + waitingStatements());
    }
}
