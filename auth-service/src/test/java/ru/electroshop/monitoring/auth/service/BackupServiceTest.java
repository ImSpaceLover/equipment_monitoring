package ru.electroshop.monitoring.auth.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.electroshop.monitoring.auth.dto.BackupDto;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BackupServiceTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-14T10:15:30Z"), ZoneOffset.UTC);

    @Test
    void requestCreatesRequestFileAndDirectory(@TempDir Path dir) throws Exception {
        BackupService s = new BackupService(dir, clock);
        BackupDto b = s.request("admin");
        assertThat(b.name()).isEqualTo("backup_20261214_101530");
        assertThat(b.status()).isEqualTo("requested");
        Path req = dir.resolve("requests/backup_20261214_101530.req");
        assertThat(req).exists();
        assertThat(Files.readString(req)).contains("requestedBy=admin");
        assertThat(s.request("admin").name()).isEqualTo("backup_20261214_101530_2");
        assertThat(s.status("backup_20261214_101530")).get().extracting(BackupDto::status).isEqualTo("requested");
    }

    @Test
    void listsDumpsPendingAndFailed(@TempDir Path dir) throws Exception {
        BackupService s = new BackupService(dir, clock);
        Files.createDirectories(dir.resolve("requests"));
        Files.write(dir.resolve("backup_20261201_000000.dump"), new byte[]{1, 2, 3});
        Files.writeString(dir.resolve("requests/backup_20261201_000000.done"), "");
        Files.writeString(dir.resolve("requests/backup_20261202_000000.err"), "");
        Files.writeString(dir.resolve("requests/backup_20261202_000000.log"), "pg_dump: connection refused");
        Files.writeString(dir.resolve("requests/backup_20261203_000000.req"), "");
        Files.writeString(dir.resolve("backup_20261203_000000.dump.part"), "");

        List<BackupDto> list = s.list();
        assertThat(list).extracting(BackupDto::name).containsExactly(
                "backup_20261203_000000", "backup_20261202_000000", "backup_20261201_000000");
        assertThat(list).extracting(BackupDto::status).containsExactly("running", "failed", "done");
        assertThat(list.get(2).size()).isEqualTo(3L);
        assertThat(list.get(2).file()).isEqualTo("backup_20261201_000000.dump");
        assertThat(list.get(1).message()).contains("connection refused");
        assertThat(s.dumpFile("backup_20261201_000000")).isPresent();
        assertThat(s.dumpFile("backup_20261202_000000")).isEmpty();
    }

    @Test
    void rejectsPathTraversal(@TempDir Path dir) {
        BackupService s = new BackupService(dir, clock);
        assertThat(s.status("../etc/passwd")).isEmpty();
        assertThat(s.dumpFile("..")).isEmpty();
        assertThat(BackupService.normalize("backup_1.dump")).isEqualTo("backup_1");
    }

    @Test
    void emptyDirectoryGivesEmptyList(@TempDir Path dir) {
        assertThat(new BackupService(dir.resolve("missing"), clock).list()).isEmpty();
    }
}
