package ru.electroshop.monitoring.processing.service;

import ru.electroshop.monitoring.processing.dto.ValidationResult;
import ru.electroshop.monitoring.common.messages.TestResultsMessage;
import ru.electroshop.monitoring.common.model.ParameterCodes;
import ru.electroshop.monitoring.common.model.ReasonCodes;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Checks of a test protocol (spec 5.4), pure logic:
 * <ul>
 * <li>test conditions against test_condition (min/max) -> remark TEST_CONDITIONS (also when a condition is missing);</li>
 * <li>verification of the measuring instrument (verified_until &gt;= test date) -> remark INSTRUMENT_VERIFICATION;</li>
 * <li>result values inside the admissible unit range (validity_rule min/max) -> remark UNIT_RANGE;</li>
 * <li>result values against test_norm -> informative notes (do not block).</li>
 * </ul>
 */
public final class TestValidator {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    /** Short Russian labels (feminine nouns) of the standard test conditions. */
    private static final Map<String, String> LABELS = Map.of(
            ParameterCodes.AIR_HUMIDITY, "Относительная влажность",
            ParameterCodes.INSULATION_TEMP, "Температура изоляции");

    private TestValidator() {
    }

    /** Limits with name, unit and regulation (used for conditions, unit ranges and norms). */
    public record Limit(String parameterCode, String name, String unit, Double min, Double max, String regulation,
                        String clause) {
    }

    /** Instrument of the protocol; null if the protocol has no instrument. */
    public record Instrument(String name, String serialNo, LocalDate verifiedUntil, LocalDate testDate) {
    }

    public static ValidationResult validate(TestResultsMessage msg, List<Limit> conditions, Map<String, Limit> unitRanges,
                                            List<Limit> norms, Instrument instrument) {
        List<ValidationResult.Remark> remarks = new ArrayList<>();
        List<ValidationResult.Note> notes = new ArrayList<>();

        Map<String, Double> condValues = new HashMap<>();
        if (msg.conditions() != null) {
            msg.conditions().forEach(c -> condValues.put(c.parameterCode(), c.value()));
        }
        for (Limit l : conditions) {
            Double v = condValues.get(l.parameterCode());
            String label = LABELS.get(l.parameterCode());
            if (v == null) {
                remarks.add(new ValidationResult.Remark(l.parameterCode(), ReasonCodes.TEST_CONDITIONS,
                        "Не указано условие испытания «" + l.name() + "»" + ref(l)));
            } else if (l.max() != null && v > l.max()) {
                remarks.add(new ValidationResult.Remark(l.parameterCode(), ReasonCodes.TEST_CONDITIONS,
                        (label != null ? label + " " + num(v, l.unit()) + " выше допустимой "
                                : "Условие «" + l.name() + "» " + num(v, l.unit()) + " выше допустимого значения ")
                                + num(l.max(), l.unit()) + ref(l)));
            } else if (l.min() != null && v < l.min()) {
                remarks.add(new ValidationResult.Remark(l.parameterCode(), ReasonCodes.TEST_CONDITIONS,
                        (label != null ? label + " " + num(v, l.unit()) + " ниже допустимой "
                                : "Условие «" + l.name() + "» " + num(v, l.unit()) + " ниже допустимого значения ")
                                + num(l.min(), l.unit()) + ref(l)));
            }
        }

        if (instrument != null && instrument.verifiedUntil() != null && instrument.testDate() != null
                && instrument.verifiedUntil().isBefore(instrument.testDate())) {
            remarks.add(new ValidationResult.Remark(null, ReasonCodes.INSTRUMENT_VERIFICATION,
                    "Поверка средства измерений «" + instrument.name() + "» (зав. № " + instrument.serialNo()
                            + ") действительна до " + DATE.format(instrument.verifiedUntil())
                            + ", испытание проведено " + DATE.format(instrument.testDate())));
        }

        Map<String, Limit> normByParam = new HashMap<>();
        norms.forEach(n -> normByParam.put(n.parameterCode(), n));
        if (msg.results() != null) {
            for (TestResultsMessage.Result r : msg.results()) {
                if (r.value() == null) {
                    continue;
                }
                double v = r.value();
                Limit range = unitRanges.get(r.parameterCode());
                if (range != null && ((range.min() != null && v < range.min())
                        || (range.max() != null && v > range.max()))) {
                    remarks.add(new ValidationResult.Remark(r.parameterCode(), ReasonCodes.UNIT_RANGE,
                            "Значение «" + range.name() + "» " + num(v, range.unit())
                                    + " вне допустимого диапазона единиц измерения ["
                                    + (range.min() != null ? plain(range.min()) : "-∞") + "; "
                                    + (range.max() != null ? plain(range.max()) : "+∞") + "]"
                                    + (range.unit() != null ? " " + unit(range.unit()) : "")));
                    continue;
                }
                Limit norm = normByParam.get(r.parameterCode());
                if (norm != null) {
                    if (norm.min() != null && v < norm.min()) {
                        notes.add(new ValidationResult.Note(r.parameterCode(), "«" + norm.name() + "» "
                                + num(v, norm.unit()) + " ниже нормы " + num(norm.min(), norm.unit()) + ref(norm)));
                    } else if (norm.max() != null && v > norm.max()) {
                        notes.add(new ValidationResult.Note(r.parameterCode(), "«" + norm.name() + "» "
                                + num(v, norm.unit()) + " выше нормы " + num(norm.max(), norm.unit()) + ref(norm)));
                    }
                }
            }
        }
        return new ValidationResult(remarks.isEmpty(), remarks, notes);
    }

    private static String ref(Limit l) {
        if (l.regulation() == null) {
            return "";
        }
        return " (" + l.regulation() + (l.clause() != null ? ", п. " + l.clause() : "") + ")";
    }

    static String num(double v, String unit) {
        String u = unit(unit);
        return plain(v) + (u.isEmpty() ? "" : " " + u);
    }

    static String plain(double v) {
        return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
    }

    static String unit(String unit) {
        if (unit == null) {
            return "";
        }
        return switch (unit) {
            case "degC" -> "°C";
            case "MOhm" -> "МОм";
            case "kV" -> "кВ";
            case "g/t" -> "г/т";
            default -> unit;
        };
    }
}
