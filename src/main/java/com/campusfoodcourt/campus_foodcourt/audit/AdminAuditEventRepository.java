package com.campusfoodcourt.campus_foodcourt.audit;

import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Deliberately narrow: extends the marker {@link Repository}, not {@code JpaRepository}/{@code CrudRepository}, so the
 * only operations that exist are the two declared here. There are no delete, deleteAll, update or batch methods for
 * application code to call. ({@code saveAndFlush} is implemented by Spring Data's standard JPA repository; declaring
 * it here exposes just that one method.)
 * <p>
 * The database enforces the same rule independently: UPDATE, DELETE and TRUNCATE on admin_audit_events are rejected
 * by triggers (migration V10), and the entity is {@code @Immutable}.
 */
public interface AdminAuditEventRepository extends Repository<AdminAuditEvent, UUID> {

    /** Inserts a new event and flushes, so a failure surfaces inside the audited action's transaction. */
    <S extends AdminAuditEvent> S saveAndFlush(S event);

    /** Every event about one target, oldest first. */
    List<AdminAuditEvent> findByTargetTypeAndTargetIdOrderByOccurredAtAscIdAsc(AdminAuditTargetType targetType,
                                                                              UUID targetId);
}
