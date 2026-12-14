package ru.electroshop.monitoring.auth.service;

import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.electroshop.monitoring.auth.dto.AuditEntryDto;
import ru.electroshop.monitoring.auth.dto.PageDto;
import ru.electroshop.monitoring.auth.entity.AppUser;
import ru.electroshop.monitoring.auth.entity.AuditLog;
import ru.electroshop.monitoring.auth.repository.AppUserRepository;
import ru.electroshop.monitoring.auth.repository.AuditLogRepository;
import ru.electroshop.monitoring.common.audit.AuditPublisher;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.messages.AuditEvent;
import tools.jackson.core.type.TypeReference;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Audit journal. Own actions of auth-service are published to topic "audit" like in every other service
 * ({@link #record}); {@link #store} (called by the Kafka listener) is the only writer of audit_log, so no duplicates.
 */
@Service
public class AuditService {
    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    static final int MAX_CODE_LEN = 40;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final AuditLogRepository auditLogRepository;
    private final AppUserRepository userRepository;
    private final ObjectProvider<AuditPublisher> publisher;

    public AuditService(AuditLogRepository auditLogRepository, AppUserRepository userRepository,
                        ObjectProvider<AuditPublisher> publisher) {
        this.auditLogRepository = auditLogRepository;
        this.userRepository = userRepository;
        this.publisher = publisher;
    }

    /** Publishes an action of auth-service to Kafka (stored by the listener of this service). */
    public void record(String userLogin, String action, String objectType, Long objectId, Map<String, Object> details) {
        AuditPublisher p = publisher.getIfAvailable();
        if (p == null) {
            log.warn("No AuditPublisher (Kafka not configured), audit event {} {} dropped", action, objectType);
            return;
        }
        p.publish(userLogin == null ? "system" : userLogin, action, objectType, objectId, details);
    }

    /** Maps an audit event to an audit_log row: user by login (null for "system" or unknown logins). */
    @Transactional
    public AuditLog store(AuditEvent e) {
        AuditLog row = new AuditLog();
        AppUser user = e.userLogin() == null ? null : userRepository.findByLogin(e.userLogin()).orElse(null);
        row.setUser(user);
        row.setTs(e.ts() != null ? e.ts() : Instant.now());
        row.setAction(code(e.action(), "UNKNOWN"));
        row.setObjectType(code(e.objectType(), "UNKNOWN"));
        row.setObjectId(e.objectId());
        Map<String, Object> details = e.details();
        if (user == null && e.userLogin() != null && !"system".equals(e.userLogin())) {
            // keep the login of unknown users (e.g. failed login with a wrong name) in details
            details = new java.util.LinkedHashMap<>(details == null ? Map.of() : details);
            details.putIfAbsent("userLogin", e.userLogin());
        }
        row.setDetails(details == null ? null : KafkaJson.write(details));
        return auditLogRepository.save(row);
    }

    private static String code(String v, String dflt) {
        if (v == null || v.isBlank()) {
            return dflt;
        }
        return v.length() > MAX_CODE_LEN ? v.substring(0, MAX_CODE_LEN) : v;
    }

    @Transactional(readOnly = true)
    public PageDto<AuditEntryDto> search(Instant from, Instant to, String userLogin, String action, String objectType,
                                         int page, int size) {
        Specification<AuditLog> spec = (root, query, cb) -> {
            List<Predicate> ps = new ArrayList<>();
            if (from != null) {
                ps.add(cb.greaterThanOrEqualTo(root.get("ts"), from));
            }
            if (to != null) {
                ps.add(cb.lessThan(root.get("ts"), to));
            }
            if (userLogin != null && !userLogin.isBlank()) {
                ps.add(cb.equal(cb.lower(root.join("user", JoinType.INNER).get("login")), userLogin.toLowerCase()));
            }
            if (action != null && !action.isBlank()) {
                ps.add(cb.equal(root.get("action"), action));
            }
            if (objectType != null && !objectType.isBlank()) {
                ps.add(cb.equal(root.get("objectType"), objectType));
            }
            return cb.and(ps.toArray(Predicate[]::new));
        };
        int safeSize = Math.max(1, Math.min(size, 500));
        Page<AuditLog> result = auditLogRepository.findAll(spec,
                PageRequest.of(Math.max(page, 0), safeSize, Sort.by(Sort.Order.desc("ts"), Sort.Order.desc("id"))));
        return PageDto.of(result.map(AuditService::toDto));
    }

    static AuditEntryDto toDto(AuditLog a) {
        AppUser u = a.getUser();
        Map<String, Object> details = null;
        if (a.getDetails() != null) {
            try {
                details = KafkaJson.MAPPER.readValue(a.getDetails(), MAP_TYPE);
            } catch (Exception ex) {
                details = Map.of("raw", a.getDetails());
            }
        }
        return new AuditEntryDto(a.getId(), a.getTs(), u == null ? null : u.getId(), u == null ? null : u.getLogin(),
                u == null ? null : u.getFullName(), a.getAction(), a.getObjectType(), a.getObjectId(), details);
    }
}
