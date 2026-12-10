package com.campusfoodcourt.campus_foodcourt.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

/**
 * Records audited administrative actions in admin_audit_events.
 * <p>
 * {@link Propagation#MANDATORY}: an event can only be written inside the transaction of the action it describes, so
 * both commit together or roll back together. An action can therefore never be committed without its event, and a
 * failed action never leaves an event behind.
 */
@Service
public class AdminAuditService {

    private static final Logger log = LoggerFactory.getLogger(AdminAuditService.class);

    private final AdminAuditEventRepository repository;
    private final Clock clock;

    public AdminAuditService(AdminAuditEventRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(long actorUserId, AdminAuditAction action, UUID targetId) {
        repository.saveAndFlush(new AdminAuditEvent(actorUserId, action, targetId, clock));
        log.info("Admin action {} on {} {} by user id {}", action, action.targetType(), targetId, actorUserId);
    }
}
