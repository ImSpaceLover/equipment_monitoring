package ru.electroshop.monitoring.auth.controller;

import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.electroshop.monitoring.auth.dto.LoginRequest;
import ru.electroshop.monitoring.auth.dto.TokenResponse;
import ru.electroshop.monitoring.auth.dto.UserDto;
import ru.electroshop.monitoring.auth.service.AuthService;
import ru.electroshop.monitoring.common.security.CurrentUser;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /** Public. 401 {error, message} on wrong login/password or inactive user. */
    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest req) {
        return authService.login(req.login(), req.password());
    }

    /** Public path, but requires "Authorization: Bearer &lt;valid token&gt;"; the user must still be active. */
    @PostMapping("/refresh")
    public TokenResponse refresh(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return authService.refresh(authorization);
    }

    /** Any authenticated user. */
    @GetMapping("/me")
    public UserDto me() {
        return authService.me(CurrentUser.require().login());
    }
}
