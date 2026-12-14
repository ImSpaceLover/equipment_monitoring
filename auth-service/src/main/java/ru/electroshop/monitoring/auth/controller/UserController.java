package ru.electroshop.monitoring.auth.controller;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.electroshop.monitoring.auth.dto.CreateUserRequest;
import ru.electroshop.monitoring.auth.dto.PasswordRequest;
import ru.electroshop.monitoring.auth.dto.RoleDto;
import ru.electroshop.monitoring.auth.dto.RoleRequest;
import ru.electroshop.monitoring.auth.dto.UpdateUserRequest;
import ru.electroshop.monitoring.auth.dto.UserDto;
import ru.electroshop.monitoring.auth.service.UserService;
import ru.electroshop.monitoring.common.security.CurrentUser;

import java.util.List;

/** Users and roles administration, ADMIN only. */
@RestController
@RequestMapping("/api/auth")
@PreAuthorize("hasRole('ADMIN')")
public class UserController {
    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping("/users")
    public List<UserDto> users() {
        return userService.listUsers();
    }

    @GetMapping("/users/{id}")
    public UserDto user(@PathVariable int id) {
        return userService.getUser(id);
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    public UserDto create(@Valid @RequestBody CreateUserRequest req) {
        return userService.createUser(req, actor());
    }

    @PutMapping("/users/{id}")
    public UserDto update(@PathVariable int id, @Valid @RequestBody UpdateUserRequest req) {
        return userService.updateUser(id, req, actor());
    }

    @PostMapping("/users/{id}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void password(@PathVariable int id, @Valid @RequestBody PasswordRequest req) {
        userService.changePassword(id, req.password(), actor());
    }

    @GetMapping("/roles")
    public List<RoleDto> roles() {
        return userService.listRoles();
    }

    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    public RoleDto createRole(@Valid @RequestBody RoleRequest req) {
        return userService.createRole(req, actor());
    }

    @PutMapping("/roles/{id}")
    public RoleDto updateRole(@PathVariable int id, @Valid @RequestBody RoleRequest req) {
        return userService.updateRole(id, req, actor());
    }

    private static String actor() {
        return CurrentUser.require().login();
    }
}
