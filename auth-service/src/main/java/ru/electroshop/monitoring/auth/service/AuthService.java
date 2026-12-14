package ru.electroshop.monitoring.auth.service;

import io.jsonwebtoken.JwtException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.electroshop.monitoring.auth.dto.TokenResponse;
import ru.electroshop.monitoring.auth.dto.UserDto;
import ru.electroshop.monitoring.auth.entity.AppUser;
import ru.electroshop.monitoring.auth.repository.AppUserRepository;
import ru.electroshop.monitoring.common.security.JwtService;
import ru.electroshop.monitoring.common.security.MonitoringPrincipal;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/** Login (BCrypt check), token refresh and current user. */
@Service
public class AuthService {
    static final String BAD_CREDENTIALS = "Неверный логин или пароль";
    /** BCrypt hash used when the login is unknown, so that the answer time does not reveal existing logins. */
    private final String dummyHash;

    private final AppUserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuditService auditService;

    public AuthService(AppUserRepository userRepository, PasswordEncoder passwordEncoder, JwtService jwtService,
                       AuditService auditService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.auditService = auditService;
        this.dummyHash = passwordEncoder.encode(java.util.UUID.randomUUID().toString());
    }

    @Transactional(readOnly = true)
    public TokenResponse login(String login, String password) {
        String normalized = login == null ? "" : login.trim();
        Optional<AppUser> found = userRepository.findByLogin(normalized);
        String hash = found.map(AppUser::getPasswordHash).filter(h -> !h.isBlank()).orElse(dummyHash);
        boolean matches = password != null && passwordEncoder.matches(password, hash);
        if (found.isEmpty() || !matches || found.get().getPasswordHash() == null || !found.get().isActive()) {
            String reason = found.isEmpty() ? "unknown login" : !matches ? "wrong password" : "user inactive";
            auditService.record(normalized, AuditActions.LOGIN_FAILED, AuditActions.OBJ_USER,
                    found.map(u -> u.getId().longValue()).orElse(null), Map.of("login", normalized, "reason", reason));
            throw ApiException.unauthorized(BAD_CREDENTIALS);
        }
        AppUser user = found.get();
        TokenResponse response = issue(user);
        auditService.record(user.getLogin(), AuditActions.LOGIN, AuditActions.OBJ_USER, user.getId().longValue(),
                Map.of("role", user.getRole().getCode()));
        return response;
    }

    /** Issues a new token for the user of a still valid token; the user must exist and be active. */
    @Transactional(readOnly = true)
    public TokenResponse refresh(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
            throw ApiException.unauthorized("Требуется действующий токен");
        }
        MonitoringPrincipal principal;
        try {
            principal = jwtService.parse(authorizationHeader.substring(7).trim());
        } catch (JwtException | IllegalArgumentException e) {
            throw ApiException.unauthorized("Токен недействителен или истёк");
        }
        AppUser user = userRepository.findByLogin(principal.login())
                .filter(AppUser::isActive)
                .orElseThrow(() -> ApiException.unauthorized("Пользователь не найден или заблокирован"));
        return issue(user);
    }

    @Transactional(readOnly = true)
    public UserDto me(String login) {
        return userRepository.findByLogin(login).map(UserDto::of)
                .orElseThrow(() -> ApiException.unauthorized("Пользователь не найден"));
    }

    TokenResponse issue(AppUser user) {
        Instant expiresAt = Instant.now().plus(jwtService.ttl());
        String token = jwtService.issue(user.getLogin(), user.getRole().getCode(), user.getId());
        return TokenResponse.bearer(token, expiresAt, UserDto.of(user));
    }
}
