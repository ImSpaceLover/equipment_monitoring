package ru.electroshop.monitoring.processing.service;

import ru.electroshop.monitoring.common.model.ReasonCodes;

import java.time.Duration;
import java.time.Instant;

/**
 * Validity of one raw sample (DESIGN section 7, spec 5.4). Checks in order, the first failing gives the reason:
 * <ol>
 * <li>OPC UA status not Good -> OPC_STATUS;</li>
 * <li>value outside [min_value, max_value] -> RANGE (a missing value is also RANGE);</li>
 * <li>|v - last valid v| / max(dt_min, 1) > max_rate_per_min -> RATE (compared with the last valid sample, so a
 * single spike flags only the spike sample; dt in model minutes);</li>
 * <li>value unchanged (|dv| &lt; 1e-9) for longer than stuck_hours (model time) -> STUCK.</li>
 * </ol>
 * The state is per channel and is not thread safe (the caller serialises access).
 */
public final class ValidityChecker {
    public static final String GOOD = "Good";
    private static final double EPS = 1e-9;

    private ValidityChecker() {
    }

    /** Limits of validity_rule; null = check disabled. */
    public record Rule(Double min, Double max, Double maxRatePerMin, Double stuckHours) {
        public static final Rule NONE = new Rule(null, null, null, null);
    }

    public record Result(boolean valid, String reasonCode) {
        public static final Result VALID = new Result(true, null);

        static Result invalid(String reason) {
            return new Result(false, reason);
        }
    }

    /** Per-channel state. */
    public static final class State {
        Double lastValidValue;
        Instant lastValidTs;
        Double lastValue;
        Instant sameSince;
    }

    public static Result check(Rule rule, State st, Instant ts, Double value, String opcStatus) {
        if (rule == null) {
            rule = Rule.NONE;
        }
        if (opcStatus != null && !GOOD.equalsIgnoreCase(opcStatus)) {
            return Result.invalid(ReasonCodes.OPC_STATUS);
        }
        if (value == null || value.isNaN() || value.isInfinite()) {
            return Result.invalid(ReasonCodes.RANGE);
        }
        boolean same = st.lastValue != null && Math.abs(value - st.lastValue) < EPS;
        if (!same || st.sameSince == null) {
            st.sameSince = ts;
        }
        st.lastValue = value;

        String reason = null;
        if ((rule.min() != null && value < rule.min()) || (rule.max() != null && value > rule.max())) {
            reason = ReasonCodes.RANGE;
        } else if (rule.maxRatePerMin() != null && st.lastValidValue != null) {
            double dtMin = Duration.between(st.lastValidTs, ts).toMillis() / 60000.0;
            double rate = Math.abs(value - st.lastValidValue) / Math.max(dtMin, 1.0);
            if (rate > rule.maxRatePerMin()) {
                reason = ReasonCodes.RATE;
            }
        }
        if (reason == null && rule.stuckHours() != null && same) {
            double stuckMs = rule.stuckHours() * 3_600_000.0;
            if (Duration.between(st.sameSince, ts).toMillis() > stuckMs) {
                reason = ReasonCodes.STUCK;
            }
        }
        if (reason != null) {
            return Result.invalid(reason);
        }
        st.lastValidValue = value;
        st.lastValidTs = ts;
        return Result.VALID;
    }
}
