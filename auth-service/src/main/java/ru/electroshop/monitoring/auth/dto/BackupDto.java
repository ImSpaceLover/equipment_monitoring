package ru.electroshop.monitoring.auth.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * Backup state. status: requested (request file waiting for the backup-agent), running (pg_dump in progress),
 * done (dump file present), failed (agent left an .err file; message = pg_dump stderr).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BackupDto(String name, String status, String file, Long size, Instant created, String message) {
}
