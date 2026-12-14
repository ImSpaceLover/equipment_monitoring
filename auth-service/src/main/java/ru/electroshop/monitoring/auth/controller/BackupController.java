package ru.electroshop.monitoring.auth.controller;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.electroshop.monitoring.auth.dto.BackupDto;
import ru.electroshop.monitoring.auth.service.ApiException;
import ru.electroshop.monitoring.auth.service.AuditActions;
import ru.electroshop.monitoring.auth.service.AuditService;
import ru.electroshop.monitoring.auth.service.BackupService;
import ru.electroshop.monitoring.common.security.CurrentUser;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Database backups (pg_dump by the backup-agent sidecar), ADMIN only. */
@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
public class BackupController {
    private final BackupService backupService;
    private final AuditService auditService;

    public BackupController(BackupService backupService, AuditService auditService) {
        this.backupService = backupService;
        this.auditService = auditService;
    }

    @PostMapping("/backup")
    public BackupDto backup() {
        String actor = CurrentUser.require().login();
        BackupDto b = backupService.request(actor);
        auditService.record(actor, AuditActions.BACKUP, AuditActions.OBJ_BACKUP, null, Map.of("name", b.name()));
        return b;
    }

    @GetMapping("/backups")
    public List<BackupDto> backups() {
        return backupService.list();
    }

    @GetMapping("/backups/{name}")
    public BackupDto status(@PathVariable String name) {
        return backupService.status(BackupService.normalize(name))
                .orElseThrow(() -> ApiException.notFound("Резервная копия '" + name + "' не найдена"));
    }

    @GetMapping("/backups/{name}/download")
    public ResponseEntity<Resource> download(@PathVariable String name) {
        String n = BackupService.normalize(name);
        Path file = backupService.dumpFile(n)
                .orElseThrow(() -> ApiException.notFound("Файл резервной копии '" + name + "' не найден"));
        auditService.record(CurrentUser.require().login(), AuditActions.BACKUP_DOWNLOAD, AuditActions.OBJ_BACKUP,
                null, Map.of("name", n));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.getFileName().toString()).build().toString())
                .body(new FileSystemResource(file));
    }
}
