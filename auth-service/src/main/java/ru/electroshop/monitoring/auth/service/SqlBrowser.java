package ru.electroshop.monitoring.auth.service;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Small, single-table SELECT reader. Never pass the submitted SQL to the service's privileged connection. */
@Service
@Transactional(readOnly = true)
public class SqlBrowser {
    private static final Set<String> TABLES = Set.of(
            "equipment", "equipment_type", "equipment_parameter", "parameter", "parameter_value", "type_parameter",
            "channel", "validity_rule", "method", "type_method", "rule", "regulations", "ml_model", "invalid_reason",
            "measurement", "calc_value", "event_type", "event", "instrument", "test_type", "test_type_parameter",
            "equipment_test_type", "sample", "sample_condition", "protocol", "protocol_condition", "test_result",
            "test_norm", "test_condition", "warning", "system_failure", "comm_session", "report", "report_equipment",
            "work_order");
    private static final int MAX_ROWS = 200;
    private static final String ID = "[a-z_][a-z_0-9]{0,62}";
    private static final Pattern SELECT = Pattern.compile(
            "select\\s+(?<fields>\\*|count\\(\\*\\)|" + ID + "(?:\\s*,\\s*" + ID + "){0,49})"
            + "\\s+from\\s+(?:monitoring\\.)?(?<table>" + ID + ")"
            + "(?:\\s+where\\s+(?<filter>" + ID + ")\\s*(?<op><>|<=|>=|=|<|>)\\s*"
            + "(?<value>'(?:[^']|'')*+'|-?[0-9]+(?:\\.[0-9]+)?|true|false))?"
            + "(?:\\s+order\\s+by\\s+(?<order>" + ID + ")(?:\\s+(?<direction>asc|desc))?)?"
            + "(?:\\s+limit\\s+(?<limit>[0-9]{1,6}))?\\s*;?", Pattern.CASE_INSENSITIVE);

    public record Column(String name, String type) {}
    public record Table(String name, String description, List<Column> columns) {}
    public record Result(String table, List<String> columns, List<List<String>> rows, boolean truncated) {}
    record Query(String table, String sql, String value, int limit) {}

    private final JdbcTemplate jdbc;

    public SqlBrowser(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Table> tables() {
        var tables = new LinkedHashMap<String, Table>();
        jdbc.query("""
                SELECT t.relname, obj_description(t.oid, 'pg_class') AS description, a.attname,
                       format_type(a.atttypid, a.atttypmod) AS type
                FROM pg_class t JOIN pg_namespace n ON n.oid = t.relnamespace
                JOIN pg_attribute a ON a.attrelid = t.oid
                WHERE n.nspname = 'monitoring' AND t.relkind IN ('r','p') AND a.attnum > 0 AND NOT a.attisdropped
                ORDER BY t.relname, a.attnum
                """, rs -> {
            String name = rs.getString("relname");
            if (TABLES.contains(name)) {
                String description = rs.getString("description");
                tables.computeIfAbsent(name, key -> new Table(key, description, new ArrayList<>()))
                        .columns().add(new Column(rs.getString("attname"), rs.getString("type")));
            }
        });
        return List.copyOf(tables.values());
    }

    private static String column(Table table, String field) {
        return table.columns.stream().map(Column::name).filter(field::equalsIgnoreCase)
                .findFirst().map(name -> "\"" + name.replace("\"", "\"\"") + "\"")
                .orElseThrow(() -> ApiException.badRequest("Неизвестный столбец «" + field + "» в " + table.name));
    }

    static Query compile(String input, List<Table> tables) {
        if (input == null || input.length() > 2000) {
            throw ApiException.badRequest("Введите SELECT длиной до 2000 символов");
        }
        var m = SELECT.matcher(input.strip());
        if (!m.matches()) {
            throw ApiException.badRequest("Допустим один SELECT из одной таблицы. Проверьте столбцы, WHERE, ORDER BY и LIMIT.");
        }
        String name = m.group("table").toLowerCase(Locale.ROOT);
        Table table = tables.stream().filter(t -> TABLES.contains(name) && t.name.equals(name)).findFirst()
                .orElseThrow(() -> ApiException.badRequest("Выберите таблицу из списка схемы monitoring"));
        String fields = m.group("fields");
        String projection = switch (fields.toLowerCase(Locale.ROOT)) {
            case "*" -> "*";
            case "count(*)" -> "count(*)";
            default -> Arrays.stream(fields.split(",")).map(String::strip).map(f -> column(table, f))
                    .collect(Collectors.joining(", "));
        };
        String sql = "SELECT " + projection + " FROM monitoring.\"" + name + "\"";
        String value = m.group("value");
        if (value != null) {
            sql += " WHERE " + column(table, m.group("filter")) + " " + m.group("op") + " ?";
            if (value.startsWith("'")) value = value.substring(1, value.length() - 1).replace("''", "'");
        }
        if (m.group("order") != null) {
            sql += " ORDER BY " + column(table, m.group("order"))
                    + ("desc".equalsIgnoreCase(m.group("direction")) ? " DESC" : " ASC");
        }
        int limit = m.group("limit") == null ? MAX_ROWS : Integer.parseInt(m.group("limit"));
        if (limit < 1 || limit > MAX_ROWS) throw ApiException.badRequest("Укажите LIMIT от 1 до " + MAX_ROWS);
        return new Query(name, sql + " LIMIT ?", value, limit);
    }

    public Result execute(String input) {
        Query query = compile(input, tables());
        try {
            return jdbc.query(connection -> {
                var statement = connection.prepareStatement(query.sql);
                statement.setQueryTimeout(5);
                int i = 1;
                if (query.value != null) statement.setObject(i++, query.value, Types.OTHER);
                statement.setInt(i, query.limit + 1);
                return statement;
            }, rs -> {
                var columns = new ArrayList<String>();
                var meta = rs.getMetaData();
                for (int i = 1; i <= meta.getColumnCount(); i++) columns.add(meta.getColumnLabel(i));
                var rows = new ArrayList<List<String>>();
                while (rows.size() < query.limit && rs.next()) {
                    var row = new ArrayList<String>();
                    for (int i = 1; i <= columns.size(); i++) row.add(rs.getString(i));
                    rows.add(row);
                }
                return new Result(query.table, columns, rows, rs.next());
            });
        } catch (QueryTimeoutException e) {
            throw ApiException.badRequest("Запрос занял больше 5 секунд. Уточните условие отбора.");
        } catch (DataAccessException e) {
            throw ApiException.badRequest("Не удалось выполнить SELECT. Проверьте тип значения и сортировку.");
        }
    }
}
