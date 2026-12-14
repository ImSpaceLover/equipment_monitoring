package ru.electroshop.monitoring.tests.service;

import ru.electroshop.monitoring.common.model.ReasonCodes;
import ru.electroshop.monitoring.tests.config.ApiException;
import ru.electroshop.monitoring.tests.dto.Dtos.Note;
import ru.electroshop.monitoring.tests.dto.Dtos.Remark;
import ru.electroshop.monitoring.tests.entity.Protocol;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure state machine of a protocol: draft --validation with remarks--> needs_fix;
 * draft --validation ok--> draft (validated) --approve--> approved; needs_fix --revise--> new draft revision.
 */
public final class ProtocolStateMachine {
    public static final String STATE_PENDING = "pending";
    public static final String STATE_OK = "ok";
    public static final String STATE_REMARKS = "remarks";

    public static final String MSG_NOT_VALIDATED = "проверка ещё не завершена";

    private ProtocolStateMachine() {
    }

    /** Result of the check of processing-service. */
    public record ValidationRecord(boolean ok, List<Remark> remarks, List<Note> notes, Instant receivedAt) {
        public ValidationRecord {
            remarks = remarks == null ? List.of() : List.copyOf(remarks);
            notes = notes == null ? List.of() : List.copyOf(notes);
        }

        public boolean clean() {
            return ok && remarks.isEmpty();
        }
    }

    /** Status after the validation callback. Only a draft changes (to needs_fix when there are remarks). */
    public static String statusAfterValidation(String current, ValidationRecord v) {
        if (Protocol.DRAFT.equals(current) && !v.clean()) {
            return Protocol.NEEDS_FIX;
        }
        return current;
    }

    public static String validationState(String status, ValidationRecord v) {
        if (v == null) {
            return Protocol.APPROVED.equals(status) ? STATE_OK : STATE_PENDING;
        }
        return v.clean() ? STATE_OK : STATE_REMARKS;
    }

    /** @throws ApiException 409 if the protocol cannot be approved */
    public static void checkApprovable(String status, ValidationRecord v) {
        if (Protocol.APPROVED.equals(status)) {
            throw ApiException.conflict("протокол уже утверждён");
        }
        if (Protocol.NEEDS_FIX.equals(status)) {
            throw ApiException.conflict("протокол требует исправления: есть замечания, создайте новую редакцию");
        }
        if (!Protocol.DRAFT.equals(status)) {
            throw ApiException.conflict("утверждение невозможно в статусе " + status);
        }
        if (v == null) {
            throw ApiException.conflict(MSG_NOT_VALIDATED);
        }
        if (!v.clean()) {
            throw ApiException.conflict("протокол имеет замечания проверки");
        }
    }

    /** @throws ApiException 409 if a new revision cannot be made from this protocol */
    public static void checkRevisable(String status, boolean hasNewerRevision) {
        if (Protocol.APPROVED.equals(status)) {
            throw ApiException.conflict("утверждённый протокол не исправляется");
        }
        if (hasNewerRevision) {
            throw ApiException.conflict("у протокола уже есть более новая редакция");
        }
    }

    /**
     * Which results become invalid and why: TEST_CONDITIONS and INSTRUMENT_VERIFICATION invalidate all results,
     * UNIT_RANGE (and any other remark naming a result parameter) only that parameter's result.
     *
     * @return result parameter code -&gt; reason code (first remark wins)
     */
    public static Map<String, String> invalidations(Collection<Remark> remarks, Collection<String> resultCodes) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Remark r : remarks) {
            String reason = r.reasonCode() == null ? ReasonCodes.TEST_CONDITIONS : r.reasonCode();
            boolean all = ReasonCodes.TEST_CONDITIONS.equals(reason)
                    || ReasonCodes.INSTRUMENT_VERIFICATION.equals(reason)
                    || r.parameterCode() == null || !resultCodes.contains(r.parameterCode());
            if (all) {
                for (String c : resultCodes) {
                    out.putIfAbsent(c, reason);
                }
            } else {
                out.putIfAbsent(r.parameterCode(), reason);
            }
        }
        return out;
    }
}
