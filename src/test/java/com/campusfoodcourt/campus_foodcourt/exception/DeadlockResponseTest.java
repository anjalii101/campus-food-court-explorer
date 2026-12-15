package com.campusfoodcourt.campus_foodcourt.exception;

import jakarta.servlet.ServletException;
import org.hibernate.exception.LockAcquisitionException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Only a genuine PostgreSQL deadlock (SQLSTATE 40P01) becomes 409 CONCURRENT_UPDATE; every other failure passes through
 * {@link GlobalExceptionHandler} unconverted, exactly as before (it reaches Spring Boot's generic 500 in the
 * application). Runs the real handler on a stub controller; no database. The end-to-end deadlock is in
 * {@code MenuConcurrencyTest}.
 */
class DeadlockResponseTest {

    @RestController
    static class FailingController {
        volatile RuntimeException failure;

        @GetMapping("/fail")
        void fail() {
            throw failure;
        }
    }

    private final FailingController controller = new FailingController();
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler(null)).build();

    private static SQLException sqlState(String state) {
        return new SQLException("database said no", state);
    }

    @Test
    void aDeadlockIsAConcurrentUpdateConflict() throws Exception {
        controller.failure = new CannotAcquireLockException("could not execute statement", sqlState("40P01"));
        mvc.perform(get("/fail"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONCURRENT_UPDATE"))
                .andExpect(content().string(not(containsString("40P01"))))
                .andExpect(content().string(not(containsString("database said no"))));
    }

    /** As thrown by Hibernate and translated by Spring: the SQLException sits deeper in the cause chain. */
    @Test
    void aDeadlockWrappedByHibernateIsRecognised() throws Exception {
        controller.failure = new CannotAcquireLockException("could not execute statement",
                new LockAcquisitionException("could not execute statement", sqlState("40P01")));
        mvc.perform(get("/fail"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONCURRENT_UPDATE"));
    }

    @Test
    void otherLockingFailuresAreNotConverted() {
        for (PessimisticLockingFailureException failure : new PessimisticLockingFailureException[] {
                new CannotAcquireLockException("lock timeout", sqlState("55P03")),         // lock_not_available
                new PessimisticLockingFailureException("serialization", sqlState("40001")), // serialization_failure
                new PessimisticLockingFailureException("no SQL cause")}) {
            assertPassesThroughUnconverted(failure);
        }
    }

    /** The SQLSTATE alone is not enough: the deadlock mapping is limited to locking failures. */
    @Test
    void unrelatedDatabaseErrorsAreNotConverted() {
        assertPassesThroughUnconverted(new DataIntegrityViolationException("odd", sqlState("40P01")));
    }

    private void assertPassesThroughUnconverted(RuntimeException failure) {
        controller.failure = failure;
        assertThatThrownBy(() -> mvc.perform(get("/fail")))
                .as("%s must not be answered by the handler", failure)
                .isInstanceOf(ServletException.class)
                .cause().isSameAs(failure);
    }
}
