package ru.electroshop.monitoring.auth.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import ru.electroshop.monitoring.auth.dto.TokenResponse;
import ru.electroshop.monitoring.auth.entity.AppUser;
import ru.electroshop.monitoring.auth.entity.Role;
import ru.electroshop.monitoring.auth.repository.AppUserRepository;
import ru.electroshop.monitoring.common.security.JwtService;
import ru.electroshop.monitoring.common.security.MonitoringPrincipal;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthServiceTest {
    private static final String SECRET = "unit-test-jwt-signing-key-0123456789abcdef";
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final JwtService jwt = new JwtService(SECRET, Duration.ofHours(8));
    private AppUserRepository repo;
    private AuditService audit;
    private AuthService service;
    private AppUser engineer;

    @BeforeEach
    void setUp() {
        repo = mock(AppUserRepository.class);
        audit = mock(AuditService.class);
        service = new AuthService(repo, encoder, jwt, audit);
        Role role = new Role("ENGINEER", "Инженер электроцеха");
        role.setId(3);
        engineer = new AppUser();
        engineer.setId(3);
        engineer.setLogin("engineer");
        engineer.setFullName("Сидоров К. П.");
        engineer.setRole(role);
        engineer.setPasswordHash(encoder.encode("engineer"));
        when(repo.findByLogin("engineer")).thenReturn(Optional.of(engineer));
        when(repo.findByLogin("nobody")).thenReturn(Optional.empty());
    }

    @Test
    void loginSuccessIssuesTokenWithClaims() {
        TokenResponse r = service.login("engineer", "engineer");
        assertThat(r.tokenType()).isEqualTo("Bearer");
        assertThat(r.expiresAt()).isAfter(Instant.now().plus(Duration.ofHours(7)));
        assertThat(r.user().login()).isEqualTo("engineer");
        assertThat(r.user().role()).isEqualTo("ENGINEER");
        assertThat(r.user().roleName()).isEqualTo("Инженер электроцеха");
        MonitoringPrincipal p = jwt.parse(r.token());
        assertThat(p.login()).isEqualTo("engineer");
        assertThat(p.role()).isEqualTo("ENGINEER");
        assertThat(p.userId()).isEqualTo(3);
        verify(audit).record(eq("engineer"), eq(AuditActions.LOGIN), eq("USER"), eq(3L), anyMap());
    }

    @Test
    void wrongPasswordIs401AndAudited() {
        assertThatThrownBy(() -> service.login("engineer", "wrong"))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
        verify(audit).record(eq("engineer"), eq(AuditActions.LOGIN_FAILED), eq("USER"), eq(3L), anyMap());
        verify(audit, never()).record(anyString(), eq(AuditActions.LOGIN), anyString(), any(), anyMap());
    }

    @Test
    void unknownLoginIs401() {
        assertThatThrownBy(() -> service.login("nobody", "x")).isInstanceOf(ApiException.class);
        verify(audit).record(eq("nobody"), eq(AuditActions.LOGIN_FAILED), eq("USER"), eq(null), anyMap());
    }

    @Test
    void inactiveUserCannotLogin() {
        engineer.setActive(false);
        assertThatThrownBy(() -> service.login("engineer", "engineer")).isInstanceOf(ApiException.class);
    }

    @Test
    void refreshIssuesNewTokenForActiveUser() {
        String token = jwt.issue("engineer", "ENGINEER", 3);
        TokenResponse r = service.refresh("Bearer " + token);
        assertThat(jwt.parse(r.token()).login()).isEqualTo("engineer");
        assertThat(r.user().id()).isEqualTo(3);
    }

    @Test
    void refreshUsesCurrentRoleFromDatabase() {
        String token = jwt.issue("engineer", "LAB", 3);
        assertThat(jwt.parse(service.refresh("Bearer " + token).token()).role()).isEqualTo("ENGINEER");
    }

    @Test
    void refreshRejectsInvalidMissingOrInactive() {
        assertThatThrownBy(() -> service.refresh(null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.refresh("Bearer garbage")).isInstanceOf(ApiException.class);
        JwtService other = new JwtService("another-signing-key-0123456789abcdefghij", Duration.ofHours(1));
        assertThatThrownBy(() -> service.refresh("Bearer " + other.issue("engineer", "ENGINEER", 3)))
                .isInstanceOf(ApiException.class);
        engineer.setActive(false);
        assertThatThrownBy(() -> service.refresh("Bearer " + jwt.issue("engineer", "ENGINEER", 3)))
                .isInstanceOf(ApiException.class);
    }
}
