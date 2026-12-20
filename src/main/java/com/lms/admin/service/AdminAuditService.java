package com.lms.admin.service;

import com.lms.admin.entity.AdminAuditLog;
import com.lms.admin.repository.AdminAuditLogRepository;
import com.lms.user.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Records privileged administrative actions for compliance and traceability.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminAuditService {

    private final AdminAuditLogRepository auditLogRepository;

    public void record(User actor, String action, String targetType, Long targetId, String details) {
        if (actor == null) {
            return;
        }
        AdminAuditLog entry = AdminAuditLog.builder()
                .actorId(actor.getId())
                .actorEmail(actor.getEmail())
                .action(action)
                .targetType(targetType)
                .targetId(targetId)
                .details(details)
                .build();
        auditLogRepository.save(entry);
        log.info("Admin audit recorded: actor={} action={} target={}:{}",
                actor.getEmail(), action, targetType, targetId);
    }
}
