package ru.electroshop.monitoring.auth.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import ru.electroshop.monitoring.auth.entity.AppUser;
import ru.electroshop.monitoring.auth.entity.AuditLog;
import ru.electroshop.monitoring.auth.repository.AppUserRepository;
import ru.electroshop.monitoring.auth.repository.AuditLogRepository;
import ru.electroshop.monitoring.common.audit.AuditPublisher;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.messages.AuditEvent;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AuditServiceTest {
    private AppUserRepository users;
    private AuditService service;
    private AppUser lab;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        AuditLogRepository logs = mock(AuditLogRepository.class);
        when(logs.save(any(AuditLog.class))).thenAnswer(inv -> inv.getArgument(0));
        users = mock(AppUserRepository.class);
        lab = new AppUser();
        lab.setId(1);
        lab.setLogin("lab");
        when(users.findByLogin(anyString())).thenReturn(Optional.empty());
        when(users.findByLogin("lab")).thenReturn(Optional.of(lab));
        service = new AuditService(logs, users, mock(ObjectProvider.class));
    }

    @Test
    void mapsEventOfKnownUser() {
        Instant ts = Instant.parse("2026-07-10T06:00:00Z");
        AuditLog row = service.store(new AuditEvent(ts, "lab", "PROTOCOL_APPROVE", "PROTOCOL", 15L,
                Map.of("equipmentId", "TSN-1")));
        assertThat(row.getUser()).isSameAs(lab);
        assertThat(row.getTs()).isEqualTo(ts);
        assertThat(row.getAction()).isEqualTo("PROTOCOL_APPROVE");
        assertThat(row.getObjectType()).isEqualTo("PROTOCOL");
        assertThat(row.getObjectId()).isEqualTo(15L);
        assertThat(KafkaJson.read(row.getDetails(), Map.class)).containsEntry("equipmentId", "TSN-1");
    }

    @Test
    void systemAndUnknownUsersHaveNullUser() {
        AuditLog sys = service.store(new AuditEvent(Instant.now(), "system", "X", "Y", null, null));
        assertThat(sys.getUser()).isNull();
        assertThat(sys.getDetails()).isNull();
        AuditLog unknown = service.store(new AuditEvent(Instant.now(), "ghost", "LOGIN_FAILED", "USER", null, Map.of()));
        assertThat(unknown.getUser()).isNull();
        assertThat(KafkaJson.read(unknown.getDetails(), Map.class)).containsEntry("userLogin", "ghost");
    }

    @Test
    void fillsDefaultsAndTruncates() {
        AuditLog row = service.store(new AuditEvent(null, null, "A".repeat(60), null, null, null));
        assertThat(row.getTs()).isNotNull();
        assertThat(row.getAction()).hasSize(40);
        assertThat(row.getObjectType()).isEqualTo("UNKNOWN");
    }

    @Test
    void toDtoParsesDetails() {
        AuditLog row = service.store(new AuditEvent(Instant.now(), "lab", "LOGIN", "USER", 1L, Map.of("role", "LAB")));
        var dto = AuditService.toDto(row);
        assertThat(dto.userLogin()).isEqualTo("lab");
        assertThat(dto.details()).containsEntry("role", "LAB");
    }

    @Test
    @SuppressWarnings("unchecked")
    void recordPublishesThroughAuditPublisher() {
        AuditPublisher publisher = mock(AuditPublisher.class);
        ObjectProvider<AuditPublisher> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(publisher);
        AuditService s = new AuditService(mock(AuditLogRepository.class), users, provider);
        s.record("admin", "BACKUP", "BACKUP", null, Map.of("name", "b"));
        org.mockito.Mockito.verify(publisher).publish("admin", "BACKUP", "BACKUP", null, Map.of("name", "b"));
    }
}
