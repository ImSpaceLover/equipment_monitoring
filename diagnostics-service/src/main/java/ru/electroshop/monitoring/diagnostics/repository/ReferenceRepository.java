package ru.electroshop.monitoring.diagnostics.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Read-only access (JDBC) to reference tables owned by other services: equipment, parameter, equipment_parameter,
 * parameter_value (passport), ml_model, app_user; plus rule/method rows in the shape the calculation needs.
 */
@Repository
public class ReferenceRepository {

    public record EquipmentRow(int id, String code, String name, int typeId, String typeCode) {
    }

    public record ParameterRow(int id, String code, String name, String unit) {
    }

    public record EquipmentParameterRow(int id, int equipmentId, String parameterCode) {
    }

    public record PassportRow(String equipmentCode, String parameterCode, double value) {
    }

    public record RuleRow(int id, int typeId, String parameterCode, int level, String comparison, double threshold,
                          double holdHours, double resetHours) {
    }

    public record MlModelRow(int id, String version, Double fitThreshold) {
    }

    private final JdbcTemplate jdbc;

    public ReferenceRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Equipment whose type applies the given method (type_method active). */
    public List<EquipmentRow> equipmentWithMethod(String methodCode) {
        return jdbc.query("""
                SELECT e.id, e.code, e.name, e.type_id, t.code AS type_code
                FROM equipment e
                JOIN equipment_type t ON t.id = e.type_id
                JOIN type_method tm ON tm.type_id = e.type_id AND tm.is_active
                JOIN method m ON m.id = tm.method_id AND m.code = ?
                WHERE e.status <> 'decommissioned'
                ORDER BY e.code
                """, (rs, i) -> new EquipmentRow(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                rs.getString(5)), methodCode);
    }

    public List<EquipmentRow> allEquipment() {
        return jdbc.query("""
                SELECT e.id, e.code, e.name, e.type_id, t.code FROM equipment e
                JOIN equipment_type t ON t.id = e.type_id ORDER BY e.code
                """, (rs, i) -> new EquipmentRow(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                rs.getString(5)));
    }

    public List<ParameterRow> parameters() {
        return jdbc.query("SELECT id, code, name, unit FROM parameter",
                (rs, i) -> new ParameterRow(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4)));
    }

    public List<EquipmentParameterRow> equipmentParameters() {
        return jdbc.query("""
                SELECT ep.id, ep.equipment_id, p.code FROM equipment_parameter ep
                JOIN parameter p ON p.id = ep.parameter_id
                """, (rs, i) -> new EquipmentParameterRow(rs.getInt(1), rs.getInt(2), rs.getString(3)));
    }

    /** Current numeric passport values (valid_from &lt;= now, valid_to null or &gt; now), latest valid_from last. */
    public List<PassportRow> currentPassportValues() {
        return jdbc.query("""
                SELECT e.code, p.code, pv.value_num
                FROM parameter_value pv
                JOIN equipment_parameter ep ON ep.id = pv.equipment_parameter_id
                JOIN equipment e ON e.id = ep.equipment_id
                JOIN parameter p ON p.id = ep.parameter_id
                WHERE pv.value_num IS NOT NULL AND pv.valid_from <= now()
                  AND (pv.valid_to IS NULL OR pv.valid_to > now())
                ORDER BY pv.valid_from, pv.id
                """, (rs, i) -> new PassportRow(rs.getString(1), rs.getString(2), rs.getDouble(3)));
    }

    public List<RuleRow> rules() {
        return jdbc.query("""
                SELECT r.id, r.type_id, p.code, r.level, r.comparison, r.threshold, r.hold_hours, r.reset_hours
                FROM rule r JOIN parameter p ON p.id = r.parameter_id ORDER BY r.id
                """, (rs, i) -> new RuleRow(rs.getInt(1), rs.getInt(2), rs.getString(3), rs.getInt(4),
                rs.getString(5), rs.getDouble(6), rs.getDouble(7), rs.getDouble(8)));
    }

    public Optional<Integer> methodId(String code) {
        return jdbc.query("SELECT id FROM method WHERE code = ?", (rs, i) -> rs.getInt(1), code).stream().findFirst();
    }

    /** Active ML model of the equipment for the method (latest id if several are active). */
    public Optional<MlModelRow> activeMlModel(int equipmentId, int methodId) {
        return jdbc.query("""
                SELECT id, version, fit_threshold FROM ml_model
                WHERE equipment_id = ? AND method_id = ? AND is_active ORDER BY id DESC LIMIT 1
                """, (rs, i) -> new MlModelRow(rs.getInt(1), rs.getString(2),
                rs.getObject(3) == null ? null : rs.getDouble(3)), equipmentId, methodId).stream().findFirst();
    }

    public Optional<String> userLogin(Integer userId) {
        if (userId == null) {
            return Optional.empty();
        }
        return jdbc.query("SELECT login FROM app_user WHERE id = ?", (rs, i) -> rs.getString(1), userId)
                .stream().findFirst();
    }
}
