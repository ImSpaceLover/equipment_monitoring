package ru.electroshop.monitoring.auth.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.electroshop.monitoring.auth.service.AuditActions;
import ru.electroshop.monitoring.auth.service.AuditService;
import ru.electroshop.monitoring.auth.service.SqlBrowser;
import ru.electroshop.monitoring.common.security.CurrentUser;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin/sql")
@PreAuthorize("hasRole('ADMIN')")
public class SqlController {
    public record Catalog(String database, String pgAdminUrl, List<SqlBrowser.Table> tables) {}
    public record Request(String sql) {}

    private final SqlBrowser browser;
    private final AuditService audit;
    private final String database;
    private final String pgAdminUrl;

    public SqlController(SqlBrowser browser, AuditService audit, @Value("${DB_NAME:monitoring}") String database,
                         @Value("${PGADMIN_URL:}") String pgAdminUrl) {
        this.browser = browser;
        this.audit = audit;
        this.database = database;
        this.pgAdminUrl = pgAdminUrl;
    }

    @GetMapping("/tables")
    public Catalog catalog() {
        return new Catalog(database, pgAdminUrl, browser.tables());
    }

    @PostMapping("/query")
    public SqlBrowser.Result query(@RequestBody Request request) {
        String actor = CurrentUser.require().login();
        SqlBrowser.Result result;
        try {
            result = browser.execute(request.sql);
        } catch (RuntimeException e) {
            audit.record(actor, AuditActions.SQL_QUERY_FAILED, AuditActions.OBJ_DATABASE, null, Map.of("name", database));
            throw e;
        }
        audit.record(actor, AuditActions.SQL_QUERY, AuditActions.OBJ_DATABASE, null,
                Map.of("name", database, "table", result.table(), "rowCount", result.rows().size()));
        return result;
    }
}
