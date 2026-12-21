package ru.electroshop.monitoring.auth.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqlBrowserTest {
    private static final List<SqlBrowser.Table> TABLES = List.of(new SqlBrowser.Table("equipment", "",
            List.of(new SqlBrowser.Column("code", "text"), new SqlBrowser.Column("id", "integer"))));

    @Test
    void rebuildsSelectAndBindsValues() {
        var query = SqlBrowser.compile("SELECT id, CODE FROM monitoring.equipment\n"
                + "WHERE code = 'a''b; c' ORDER BY id DESC LIMIT 8;", TABLES);
        assertThat(query.sql()).isEqualTo("SELECT \"id\", \"code\" FROM monitoring.\"equipment\" WHERE \"code\" = ? ORDER BY \"id\" DESC LIMIT ?");
        assertThat(query.value()).isEqualTo("a'b; c");
        assertThat(query.limit()).isEqualTo(8);
        assertThat(SqlBrowser.compile("select count(*) from equipment", TABLES).limit()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "DELETE FROM equipment", "SELECT * FROM equipment; SELECT * FROM equipment",
            "SELECT * FROM app_user", "SELECT * FROM pg_catalog.pg_class", "SELECT unknown FROM equipment",
            "SELECT * FROM equipment WHERE code = 'x' OR true", "SELECT * FROM equipment LIMIT 201",
            "SELECT * FROM equipment ORDER BY missing", "SELECT now() FROM equipment",
            "SELECT * FROM equipment WHERE id = (SELECT id FROM equipment)"})
    void rejectsUnsupportedStatements(String query) {
        assertThatThrownBy(() -> SqlBrowser.compile(query, TABLES)).isInstanceOf(ApiException.class);
    }
}
