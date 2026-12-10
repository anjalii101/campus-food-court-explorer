package com.campusfoodcourt.campus_foodcourt.audit;

import com.campusfoodcourt.campus_foodcourt.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Audit events are written only inside the audited action's transaction and share its fate. */
class AdminAuditServiceTest extends AbstractIntegrationTest {

    @Autowired
    private AdminAuditService audit;
    @Autowired
    private AdminAuditEventRepository repository;
    @Autowired
    private TransactionTemplate tx;
    @Autowired
    private JdbcTemplate jdbc;

    private long admin() {
        return jdbc.queryForObject("insert into users (name, email, password, role) values ('Auditor', ?,"
                + " 'not-a-real-hash', 'ROLE_ADMIN') returning id", Long.class, "audit-" + UUID.randomUUID() + "@campus.test");
    }

    @Test
    void cannotBeWrittenOutsideAnActionsTransaction() {
        assertThatThrownBy(() -> audit.record(admin(), AdminAuditAction.OUTLET_SUSPENDED, UUID.randomUUID()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void isRolledBackWithTheAction() {
        UUID target = UUID.randomUUID();
        long actor = admin();
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            audit.record(actor, AdminAuditAction.OUTLET_SUSPENDED, target);
            throw new IllegalStateException("the action failed after auditing");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(repository.findByTargetTypeAndTargetIdOrderByOccurredAtAscIdAsc(AdminAuditTargetType.OUTLET, target))
                .isEmpty();
    }

    @Test
    void recordsActorActionTargetTypeAndTime() {
        UUID target = UUID.randomUUID();
        long actor = admin();
        tx.executeWithoutResult(s -> audit.record(actor, AdminAuditAction.VENDOR_APPLICATION_REJECTED, target));

        assertThat(repository.findByTargetTypeAndTargetIdOrderByOccurredAtAscIdAsc(
                AdminAuditTargetType.VENDOR_APPLICATION, target)).singleElement().satisfies(e -> {
            assertThat(e.getActorUserId()).isEqualTo(actor);
            assertThat(e.getAction()).isEqualTo(AdminAuditAction.VENDOR_APPLICATION_REJECTED);
            assertThat(e.getTargetType()).isEqualTo(AdminAuditTargetType.VENDOR_APPLICATION);
            assertThat(e.getOccurredAt()).isNotNull();
        });
    }
}
