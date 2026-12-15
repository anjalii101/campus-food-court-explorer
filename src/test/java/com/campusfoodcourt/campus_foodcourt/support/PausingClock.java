package com.campusfoodcourt.campus_foodcourt.support;

import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * System clock that can stop one chosen thread at its first clock read, for deterministic concurrency tests (same
 * technique as AccountStatusConcurrencyTest). Operations under test read the clock only <b>after</b> taking their row
 * locks, so a paused thread is known to hold its locks. Every other thread is never affected.
 */
public final class PausingClock extends Clock {

    private volatile Pause pause;
    private final List<Pause> additionalPauses = new CopyOnWriteArrayList<>();

    public Pause newPause() {
        Pause p = new Pause(null);
        pause = p;
        return p;
    }

    /**
     * Like {@link #newPause()}, but the bound thread stops only at its first clock read made (directly or indirectly)
     * from {@code caller}, e.g. an entity method, skipping earlier reads such as those of the security filters.
     */
    public Pause newPauseWhenCalledFrom(Class<?> caller) {
        Pause p = new Pause(caller.getName());
        pause = p;
        return p;
    }

    /**
     * Like {@link #newPauseWhenCalledFrom}, but keeps the current pause active instead of replacing it, so that two
     * operations (each bound to its own thread) can be held at once. Cleared by {@link #releaseAll()}, which tests using
     * it must call after each test.
     */
    public Pause addPauseWhenCalledFrom(Class<?> caller) {
        Pause p = new Pause(caller.getName());
        additionalPauses.add(p);
        return p;
    }

    public void releaseAll() {
        Pause p = pause;
        if (p != null) {
            p.release();
        }
        additionalPauses.forEach(Pause::release);
        additionalPauses.clear();
    }

    @Override
    public Instant instant() {
        Pause p = pause;
        if (p != null) {
            p.pauseIfBound();
        }
        for (Pause additional : additionalPauses) {
            additional.pauseIfBound();
        }
        return Instant.now();
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }

    /** One pause: the bound thread stops at its first clock read until released. */
    public static final class Pause {
        private volatile Thread thread;
        private final String callerClassName;
        private final AtomicBoolean fired = new AtomicBoolean();
        private final CountDownLatch reached = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        private Pause(String callerClassName) {
            this.callerClassName = callerClassName;
        }

        private boolean calledFromCaller() {
            return callerClassName == null || StackWalker.getInstance()
                    .walk(frames -> frames.anyMatch(f -> f.getClassName().equals(callerClassName)));
        }

        public void bindToCurrentThread() {
            thread = Thread.currentThread();
        }

        public void awaitReached() throws InterruptedException {
            if (!reached.await(20, TimeUnit.SECONDS)) {
                throw new AssertionError("The paused operation never read the clock");
            }
        }

        public void release() {
            release.countDown();
        }

        void pauseIfBound() {
            if (thread == Thread.currentThread() && calledFromCaller() && fired.compareAndSet(false, true)) {
                reached.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /**
     * Waits until some session of the (embedded) test database is blocked on a row/transaction lock, proving that the
     * second operation really waits for the first instead of relying on timing.
     */
    public static void awaitWaitingOnLock(JdbcTemplate jdbc) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbc.queryForObject("select count(*) from pg_stat_activity"
                    + " where datname = current_database() and wait_event_type = 'Lock'", Integer.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Expected the second operation to wait on a database lock, but it never did");
    }
}
