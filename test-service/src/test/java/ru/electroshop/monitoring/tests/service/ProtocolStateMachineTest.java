package ru.electroshop.monitoring.tests.service;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.tests.config.ApiException;
import ru.electroshop.monitoring.tests.dto.Dtos.Remark;
import ru.electroshop.monitoring.tests.service.ProtocolStateMachine.ValidationRecord;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProtocolStateMachineTest {
    private static final ValidationRecord OK = new ValidationRecord(true, List.of(), List.of(), null);
    private static final ValidationRecord HUMIDITY = new ValidationRecord(false,
            List.of(new Remark("AIR_HUMIDITY", "TEST_CONDITIONS", "влажность 80 % > 70 %")), List.of(), null);

    @Test
    void remarksMoveDraftToNeedsFix() {
        assertEquals("needs_fix", ProtocolStateMachine.statusAfterValidation("draft", HUMIDITY));
        assertEquals("remarks", ProtocolStateMachine.validationState("needs_fix", HUMIDITY));
    }

    @Test
    void okKeepsDraftValidated() {
        assertEquals("draft", ProtocolStateMachine.statusAfterValidation("draft", OK));
        assertEquals("ok", ProtocolStateMachine.validationState("draft", OK));
        assertEquals("pending", ProtocolStateMachine.validationState("draft", null));
    }

    @Test
    void approvedIsNotChangedByLateValidation() {
        assertEquals("approved", ProtocolStateMachine.statusAfterValidation("approved", HUMIDITY));
    }

    @Test
    void approveRules() {
        assertDoesNotThrow(() -> ProtocolStateMachine.checkApprovable("draft", OK));
        ApiException pending = assertThrows(ApiException.class, () -> ProtocolStateMachine.checkApprovable("draft", null));
        assertEquals(409, pending.status().value());
        assertEquals("проверка ещё не завершена", pending.getMessage());
        assertThrows(ApiException.class, () -> ProtocolStateMachine.checkApprovable("needs_fix", HUMIDITY));
        assertThrows(ApiException.class, () -> ProtocolStateMachine.checkApprovable("approved", OK));
        assertThrows(ApiException.class, () -> ProtocolStateMachine.checkApprovable("draft",
                new ValidationRecord(true, HUMIDITY.remarks(), List.of(), null)));
    }

    @Test
    void reviseRules() {
        assertDoesNotThrow(() -> ProtocolStateMachine.checkRevisable("needs_fix", false));
        assertThrows(ApiException.class, () -> ProtocolStateMachine.checkRevisable("needs_fix", true));
        assertThrows(ApiException.class, () -> ProtocolStateMachine.checkRevisable("approved", false));
    }

    @Test
    void invalidationsByReason() {
        List<String> results = List.of("OIL_BREAKDOWN_V", "OIL_MOISTURE");
        assertEquals(Map.of("OIL_BREAKDOWN_V", "TEST_CONDITIONS", "OIL_MOISTURE", "TEST_CONDITIONS"),
                ProtocolStateMachine.invalidations(HUMIDITY.remarks(), results));
        assertEquals(Map.of("OIL_BREAKDOWN_V", "INSTRUMENT_VERIFICATION", "OIL_MOISTURE", "INSTRUMENT_VERIFICATION"),
                ProtocolStateMachine.invalidations(List.of(new Remark(null, "INSTRUMENT_VERIFICATION", "x")), results));
        assertEquals(Map.of("OIL_MOISTURE", "UNIT_RANGE"),
                ProtocolStateMachine.invalidations(List.of(new Remark("OIL_MOISTURE", "UNIT_RANGE", "x")), results));
    }
}
