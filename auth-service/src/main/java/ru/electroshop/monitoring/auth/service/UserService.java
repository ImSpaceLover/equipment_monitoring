package ru.electroshop.monitoring.auth.service;

import org.springframework.data.domain.Sort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.electroshop.monitoring.auth.dto.CreateUserRequest;
import ru.electroshop.monitoring.auth.dto.RoleDto;
import ru.electroshop.monitoring.auth.dto.RoleRequest;
import ru.electroshop.monitoring.auth.dto.UpdateUserRequest;
import ru.electroshop.monitoring.auth.dto.UserDto;
import ru.electroshop.monitoring.auth.entity.AppUser;
import ru.electroshop.monitoring.auth.entity.Role;
import ru.electroshop.monitoring.auth.repository.AppUserRepository;
import ru.electroshop.monitoring.auth.repository.RoleRepository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Users and roles administration (ADMIN). Every change is audited; password hashes never leave the service. */
@Service
public class UserService {
    private final AppUserRepository userRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;

    public UserService(AppUserRepository userRepository, RoleRepository roleRepository,
                       PasswordEncoder passwordEncoder, AuditService auditService) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<UserDto> listUsers() {
        return userRepository.findAll(Sort.by("id")).stream().map(UserDto::of).toList();
    }

    @Transactional(readOnly = true)
    public UserDto getUser(int id) {
        return UserDto.of(findUser(id));
    }

    @Transactional
    public UserDto createUser(CreateUserRequest req, String actor) {
        String login = req.login().trim();
        if (userRepository.existsByLogin(login)) {
            throw ApiException.conflict("Пользователь с логином '" + login + "' уже существует");
        }
        AppUser u = new AppUser();
        u.setLogin(login);
        u.setFullName(req.fullName().trim());
        u.setRole(findRole(req.roleCode()));
        u.setActive(req.isActive() == null || req.isActive());
        u.setPasswordHash(passwordEncoder.encode(req.password()));
        u = userRepository.save(u);
        auditService.record(actor, AuditActions.USER_CREATE, AuditActions.OBJ_USER, u.getId().longValue(),
                Map.of("login", u.getLogin(), "role", u.getRole().getCode(), "isActive", u.isActive()));
        return UserDto.of(u);
    }

    @Transactional
    public UserDto updateUser(int id, UpdateUserRequest req, String actor) {
        AppUser u = findUser(id);
        boolean self = Objects.equals(u.getLogin(), actor);
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("login", u.getLogin());
        if (req.fullName() != null && !req.fullName().isBlank() && !req.fullName().trim().equals(u.getFullName())) {
            changes.put("fullName", req.fullName().trim());
            u.setFullName(req.fullName().trim());
        }
        if (req.roleCode() != null && !req.roleCode().equals(u.getRole().getCode())) {
            if (self) {
                throw ApiException.badRequest("Нельзя изменить собственную роль");
            }
            Role role = findRole(req.roleCode());
            changes.put("role", role.getCode());
            changes.put("previousRole", u.getRole().getCode());
            u.setRole(role);
        }
        if (req.isActive() != null && req.isActive() != u.isActive()) {
            if (self && !req.isActive()) {
                throw ApiException.badRequest("Нельзя заблокировать собственную учётную запись");
            }
            changes.put("isActive", req.isActive());
            u.setActive(req.isActive());
        }
        if (req.password() != null && !req.password().isEmpty()) {
            u.setPasswordHash(passwordEncoder.encode(req.password()));
            changes.put("passwordChanged", true);
        }
        auditService.record(actor, AuditActions.USER_UPDATE, AuditActions.OBJ_USER, u.getId().longValue(), changes);
        return UserDto.of(u);
    }

    @Transactional
    public void changePassword(int id, String password, String actor) {
        AppUser u = findUser(id);
        u.setPasswordHash(passwordEncoder.encode(password));
        auditService.record(actor, AuditActions.PASSWORD_CHANGE, AuditActions.OBJ_USER, u.getId().longValue(),
                Map.of("login", u.getLogin()));
    }

    @Transactional(readOnly = true)
    public List<RoleDto> listRoles() {
        return roleRepository.findAll(Sort.by("id")).stream().map(RoleDto::of).toList();
    }

    @Transactional
    public RoleDto createRole(RoleRequest req, String actor) {
        if (req.code() == null || req.code().isBlank()) {
            throw ApiException.badRequest("Не указан код роли");
        }
        if (roleRepository.existsByCode(req.code())) {
            throw ApiException.conflict("Роль '" + req.code() + "' уже существует");
        }
        Role r = roleRepository.save(new Role(req.code(), req.name().trim()));
        auditService.record(actor, AuditActions.ROLE_CREATE, AuditActions.OBJ_ROLE, r.getId().longValue(),
                Map.of("code", r.getCode(), "name", r.getName()));
        return RoleDto.of(r);
    }

    /** Only the name can be changed: the code is used in tokens and access rules. */
    @Transactional
    public RoleDto updateRole(int id, RoleRequest req, String actor) {
        Role r = roleRepository.findById(id).orElseThrow(() -> ApiException.notFound("Роль " + id + " не найдена"));
        if (req.code() != null && !req.code().equals(r.getCode())) {
            throw ApiException.badRequest("Код роли изменить нельзя");
        }
        String old = r.getName();
        r.setName(req.name().trim());
        auditService.record(actor, AuditActions.ROLE_UPDATE, AuditActions.OBJ_ROLE, r.getId().longValue(),
                Map.of("code", r.getCode(), "name", r.getName(), "previousName", old));
        return RoleDto.of(r);
    }

    private AppUser findUser(int id) {
        return userRepository.findById(id).orElseThrow(() -> ApiException.notFound("Пользователь " + id + " не найден"));
    }

    private Role findRole(String code) {
        return roleRepository.findByCode(code)
                .orElseThrow(() -> ApiException.badRequest("Неизвестная роль '" + code + "'"));
    }
}
