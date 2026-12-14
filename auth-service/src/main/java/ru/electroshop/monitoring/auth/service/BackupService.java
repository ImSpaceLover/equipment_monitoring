package ru.electroshop.monitoring.auth.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.auth.dto.BackupDto;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Backups through the backup-agent sidecar (deploy/backup-agent.sh), which shares the "backups" volume:
 * auth-service writes ${BACKUP_DIR}/requests/&lt;name&gt;.req; the agent runs pg_dump into ${BACKUP_DIR}/&lt;name&gt;.dump
 * (via &lt;name&gt;.dump.part) and renames the request to .done, or to .err with pg_dump stderr in &lt;name&gt;.log.
 */
@Service
public class BackupService {
    public static final String STATUS_REQUESTED = "requested";
    public static final String STATUS_RUNNING = "running";
    public static final String STATUS_DONE = "done";
    public static final String STATUS_FAILED = "failed";

    private static final DateTimeFormatter NAME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    private static final Pattern NAME_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,100}");
    private static final String DUMP = ".dump";

    private final Path backupDir;
    private final Clock clock;

    @Autowired
    public BackupService(@Value("${backup.dir:${BACKUP_DIR:/backups}}") String backupDir) {
        this(Path.of(backupDir), Clock.systemDefaultZone());
    }

    public BackupService(Path backupDir, Clock clock) {
        this.backupDir = backupDir;
        this.clock = clock;
    }

    public Path requestsDir() {
        return backupDir.resolve("requests");
    }

    /** Creates the request file backup_yyyyMMdd_HHmmss.req (a suffix _2, _3... if the name is taken). */
    public BackupDto request(String requestedBy) {
        try {
            Files.createDirectories(requestsDir());
            String base = "backup_" + LocalDateTime.now(clock).format(NAME_FORMAT);
            String name = base;
            for (int i = 2; exists(name); i++) {
                name = base + "_" + i;
            }
            String content = "name=" + name + "\nrequestedBy=" + requestedBy + "\nrequestedAt=" + Instant.now(clock) + "\n";
            Files.writeString(requestsDir().resolve(name + ".req"), content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return new BackupDto(name, STATUS_REQUESTED, null, null, Instant.now(clock), null);
        } catch (IOException e) {
            throw new UncheckedIOException("Не удалось создать запрос резервного копирования в " + backupDir, e);
        }
    }

    private boolean exists(String name) {
        Path r = requestsDir();
        return Files.exists(r.resolve(name + ".req")) || Files.exists(r.resolve(name + ".done"))
                || Files.exists(r.resolve(name + ".err")) || Files.exists(backupDir.resolve(name + DUMP));
    }

    /** Dumps (done) and not finished / failed requests, newest first. */
    public List<BackupDto> list() {
        Map<String, BackupDto> result = new LinkedHashMap<>();
        for (Path p : files(backupDir, DUMP)) {
            String name = strip(p, DUMP);
            result.put(name, done(name, p));
        }
        for (Path p : files(requestsDir(), ".req")) {
            String name = strip(p, ".req");
            result.putIfAbsent(name, status(name).orElseThrow());
        }
        for (Path p : files(requestsDir(), ".err")) {
            String name = strip(p, ".err");
            result.putIfAbsent(name, status(name).orElseThrow());
        }
        List<BackupDto> list = new ArrayList<>(result.values());
        list.sort(Comparator.comparing(BackupDto::name).reversed());
        return list;
    }

    public Optional<BackupDto> status(String name) {
        if (!validName(name)) {
            return Optional.empty();
        }
        Path dump = backupDir.resolve(name + DUMP);
        if (Files.isRegularFile(dump)) {
            return Optional.of(done(name, dump));
        }
        Path req = requestsDir().resolve(name + ".req");
        if (Files.isRegularFile(req)) {
            boolean running = Files.exists(backupDir.resolve(name + DUMP + ".part"));
            return Optional.of(new BackupDto(name, running ? STATUS_RUNNING : STATUS_REQUESTED, null, null,
                    created(req), null));
        }
        Path err = requestsDir().resolve(name + ".err");
        if (Files.isRegularFile(err)) {
            return Optional.of(new BackupDto(name, STATUS_FAILED, null, null, created(err), errorText(name)));
        }
        return Optional.empty();
    }

    /** Path of a finished dump, if it exists. */
    public Optional<Path> dumpFile(String name) {
        if (!validName(name)) {
            return Optional.empty();
        }
        Path dump = backupDir.resolve(name + DUMP);
        return Files.isRegularFile(dump) ? Optional.of(dump) : Optional.empty();
    }

    /** Accepts "backup_x" and "backup_x.dump". */
    public static String normalize(String name) {
        return name != null && name.endsWith(DUMP) ? name.substring(0, name.length() - DUMP.length()) : name;
    }

    static boolean validName(String name) {
        return name != null && NAME_PATTERN.matcher(name).matches();
    }

    private BackupDto done(String name, Path dump) {
        try {
            return new BackupDto(name, STATUS_DONE, dump.getFileName().toString(), Files.size(dump), created(dump), null);
        } catch (IOException e) {
            return new BackupDto(name, STATUS_DONE, dump.getFileName().toString(), null, null, null);
        }
    }

    private String errorText(String name) {
        Path logFile = requestsDir().resolve(name + ".log");
        try {
            if (Files.isRegularFile(logFile)) {
                String s = Files.readString(logFile, StandardCharsets.UTF_8).strip();
                return s.length() > 2000 ? s.substring(0, 2000) : (s.isEmpty() ? "pg_dump failed" : s);
            }
        } catch (IOException ignored) {
            // fall through
        }
        return "pg_dump failed";
    }

    private static Instant created(Path p) {
        try {
            BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class);
            return a.lastModifiedTime().toInstant();
        } catch (IOException e) {
            return null;
        }
    }

    private static List<Path> files(Path dir, String suffix) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().endsWith(suffix))
                    .filter(p -> validName(strip(p, suffix))).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static String strip(Path p, String suffix) {
        String n = p.getFileName().toString();
        return n.substring(0, n.length() - suffix.length());
    }
}
