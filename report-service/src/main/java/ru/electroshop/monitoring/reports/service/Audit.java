package ru.electroshop.monitoring.reports.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.electroshop.monitoring.common.audit.AuditPublisher;
import ru.electroshop.monitoring.common.security.CurrentUser;
import ru.electroshop.monitoring.common.security.MonitoringPrincipal;

import java.util.Map;

/** Audit events (topic audit), sent after commit; login of the request user or the given system login. */
@Component
public class Audit {
    private final ObjectProvider<AuditPublisher> publisher;

    public Audit(ObjectProvider<AuditPublisher> publisher) {
        this.publisher = publisher;
    }

    public void user(String action, String objectType, Number objectId, Map<String, Object> details) {
        String login = CurrentUser.get().map(MonitoringPrincipal::login).orElse("system");
        system(login, action, objectType, objectId, details);
    }

    public void system(String login, String action, String objectType, Number objectId, Map<String, Object> details) {
        Runnable r = () -> publisher.ifAvailable(p -> p.publish(login, action, objectType,
                objectId == null ? null : objectId.longValue(), details));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }
}
