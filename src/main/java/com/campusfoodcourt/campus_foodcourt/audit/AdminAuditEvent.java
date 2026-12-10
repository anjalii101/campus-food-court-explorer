package com.campusfoodcourt.campus_foodcourt.audit;

import com.campusfoodcourt.campus_foodcourt.common.Timestamps;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One audited administrative action (table admin_audit_events, migration V10): who did what to which target, and
 * when. Append-only at three levels: {@code @Immutable} (Hibernate never issues an UPDATE for it),
 * {@link AdminAuditEventRepository} (offers no delete or update operation), and database triggers (reject UPDATE,
 * DELETE and TRUNCATE on the table).
 */
@Entity
@Table(name = "admin_audit_events")
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AdminAuditEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** users.id of the administrator. */
    @Column(name = "actor_user_id", nullable = false, updatable = false)
    private Long actorUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "action", nullable = false, updatable = false, length = 40)
    private AdminAuditAction action;

    @Enumerated(EnumType.STRING)
    @Column(name = "target_type", nullable = false, updatable = false, length = 30)
    private AdminAuditTargetType targetType;

    @Column(name = "target_id", nullable = false, updatable = false)
    private UUID targetId;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    AdminAuditEvent(long actorUserId, AdminAuditAction action, UUID targetId, Clock clock) {
        this.actorUserId = actorUserId;
        this.action = Objects.requireNonNull(action, "action");
        this.targetType = action.targetType();
        this.targetId = Objects.requireNonNull(targetId, "targetId");
        this.occurredAt = Timestamps.now(clock);
    }
}
