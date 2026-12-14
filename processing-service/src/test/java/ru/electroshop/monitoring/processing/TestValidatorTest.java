package ru.electroshop.monitoring.processing;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.processing.dto.ValidationResult;
import ru.electroshop.monitoring.processing.service.TestValidator;
import ru.electroshop.monitoring.processing.service.TestValidator.Instrument;
import ru.electroshop.monitoring.processing.service.TestValidator.Limit;
import ru.electroshop.monitoring.common.messages.TestResultsMessage;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestValidatorTest {
    private static final String STO = "СТО 34.01-23.1-001-2026";
    private static final List<Limit> CONDITIONS = List.of(
            new Limit("INSULATION_TEMP", "Температура изоляции при испытании", "degC", 5.0, null, STO, "5.2"),
            new Limit("AIR_HUMIDITY", "Относительная влажность воздуха при испытании", "%", null, 70.0, STO, "5.2"));
    private static final Map<String, Limit> RANGES = Map.of(
            "INSULATION_R", new Limit("INSULATION_R", "Сопротивление изоляции обмоток R60", "MOhm", 0.0, 1_000_000.0, STO, "5.2"));
    private static final List<Limit> NORMS = List.of(
            new Limit("INSULATION_R", "Сопротивление изоляции обмоток R60", "MOhm", 300.0, null, STO, "5.2"));
    private static final Instrument OK_INSTRUMENT = new Instrument("Мегаомметр MIC-2510", "MIC2510-04417",
            LocalDate.parse("2027-09-30"), LocalDate.parse("2026-12-10"));

    private static TestResultsMessage msg(double r60, double temp, double humidity) {
        return new TestResultsMessage(7, "TSN-1", "INSULATION_RESISTANCE",
                List.of(new TestResultsMessage.Result("INSULATION_R", r60, "MOhm")),
                List.of(new TestResultsMessage.Condition("INSULATION_TEMP", temp),
                        new TestResultsMessage.Condition("AIR_HUMIDITY", humidity)));
    }

    @Test
    void goodProtocolIsOk() {
        ValidationResult r = TestValidator.validate(msg(1200, 20, 55), CONDITIONS, RANGES, NORMS, OK_INSTRUMENT);
        assertTrue(r.ok());
        assertTrue(r.remarks().isEmpty());
        assertTrue(r.notes().isEmpty());
    }

    @Test
    void humidity80GivesRemark() {
        ValidationResult r = TestValidator.validate(msg(1200, 20, 80), CONDITIONS, RANGES, NORMS, OK_INSTRUMENT);
        assertFalse(r.ok());
        assertEquals(1, r.remarks().size());
        ValidationResult.Remark rem = r.remarks().getFirst();
        assertEquals("AIR_HUMIDITY", rem.parameterCode());
        assertEquals("TEST_CONDITIONS", rem.reasonCode());
        assertEquals("Относительная влажность 80 % выше допустимой 70 % (СТО 34.01-23.1-001-2026, п. 5.2)",
                rem.message());
    }

    @Test
    void coldInsulationGivesRemark() {
        ValidationResult r = TestValidator.validate(msg(1200, 3, 50), CONDITIONS, RANGES, NORMS, OK_INSTRUMENT);
        assertFalse(r.ok());
        assertEquals("Температура изоляции 3 °C ниже допустимой 5 °C (СТО 34.01-23.1-001-2026, п. 5.2)",
                r.remarks().getFirst().message());
    }

    @Test
    void missingConditionGivesRemark() {
        TestResultsMessage m = new TestResultsMessage(7, "TSN-1", "INSULATION_RESISTANCE",
                List.of(new TestResultsMessage.Result("INSULATION_R", 1200.0, "MOhm")),
                List.of(new TestResultsMessage.Condition("INSULATION_TEMP", 20.0)));
        ValidationResult r = TestValidator.validate(m, CONDITIONS, RANGES, NORMS, OK_INSTRUMENT);
        assertFalse(r.ok());
        assertEquals("AIR_HUMIDITY", r.remarks().getFirst().parameterCode());
    }

    @Test
    void expiredInstrumentGivesRemark() {
        Instrument expired = new Instrument("Мегаомметр ЭС0202/2-Г", "ES0202-7710", LocalDate.parse("2025-12-31"),
                LocalDate.parse("2026-12-10"));
        ValidationResult r = TestValidator.validate(msg(1200, 20, 50), CONDITIONS, RANGES, NORMS, expired);
        assertFalse(r.ok());
        assertEquals("INSTRUMENT_VERIFICATION", r.remarks().getFirst().reasonCode());
    }

    @Test
    void unitRangeGivesRemark() {
        ValidationResult r = TestValidator.validate(msg(-5, 20, 50), CONDITIONS, RANGES, NORMS, OK_INSTRUMENT);
        assertFalse(r.ok());
        assertEquals("UNIT_RANGE", r.remarks().getFirst().reasonCode());
    }

    @Test
    void outOfNormIsOnlyANote() {
        ValidationResult r = TestValidator.validate(msg(250, 20, 50), CONDITIONS, RANGES, NORMS, OK_INSTRUMENT);
        assertTrue(r.ok());
        assertEquals(1, r.notes().size());
        assertEquals("INSULATION_R", r.notes().getFirst().parameterCode());
        assertTrue(r.notes().getFirst().message().contains("ниже нормы 300 МОм"));
    }
}
