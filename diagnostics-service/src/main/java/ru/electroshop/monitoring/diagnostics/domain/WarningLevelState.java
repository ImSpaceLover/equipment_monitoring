package ru.electroshop.monitoring.diagnostics.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure level state machine of one (equipment, parameter) warning (docs/DESIGN.md section 7, spec 5.5).
 * All times are model time taken from the data.
 * <ul>
 *   <li>instantaneous level {@code l > L}: raised immediately (an acknowledged warning becomes active again);</li>
 *   <li>{@code l == L > 0}: hold_until = ts + hold(L);</li>
 *   <li>{@code 0 < l < L}: lowered to l only when ts &gt;= hold_until (the condition of level L did not repeat
 *       during its hold time);</li>
 *   <li>{@code l > 0}: last trigger = ts;</li>
 *   <li>no trigger during reset(L) since the last trigger: full reset (warning closed, level 0).</li>
 * </ul>
 * Not thread-safe; callers synchronise.
 */
public class WarningLevelState {

    /** Hold and reset durations of a level (from the rule rows of the level). */
    public interface LevelPolicy {
        Duration hold(int level);

        Duration reset(int level);
    }

    public enum Transition {
        /** a new warning was opened */
        CREATED,
        /** level raised */
        RAISED,
        /** level lowered after the hold time */
        LOWERED,
        /** same level triggered again: hold_until/value updated (not published) */
        HOLD_EXTENDED,
        /** lower level triggered during the hold time: last trigger updated only (not published) */
        TRIGGERED,
        /** warning closed after reset time without trigger */
        RESET
    }

    private int level;
    private Instant raisedAt;
    private Instant holdUntil;
    private Instant lastTrigger;
    private Instant resetAt;
    private boolean acknowledged;

    public WarningLevelState() {
    }

    /** Restores an open warning (e.g. from the database at startup). */
    public static WarningLevelState restore(int level, Instant raisedAt, Instant holdUntil, Instant lastTrigger,
                                            boolean acknowledged) {
        WarningLevelState s = new WarningLevelState();
        s.level = level;
        s.raisedAt = raisedAt;
        s.holdUntil = holdUntil;
        s.lastTrigger = lastTrigger;
        s.acknowledged = acknowledged;
        return s;
    }

    /**
     * Applies the instantaneous level {@code l} observed at model time {@code ts}.
     *
     * @return transitions in the order they happened (empty if nothing changed). A RESET may be followed by
     * CREATED when a trigger comes after a gap longer than the reset time.
     */
    public List<Transition> update(int l, Instant ts, LevelPolicy policy) {
        List<Transition> out = new ArrayList<>(2);
        if (l < 0) {
            l = 0;
        }
        if (level > 0 && lastTrigger != null && !ts.isBefore(lastTrigger.plus(policy.reset(level)))) {
            // no trigger during the reset time (also covers a data gap followed by a new trigger)
            if (l == 0 || ts.isAfter(lastTrigger.plus(policy.reset(level)))) {
                level = 0;
                resetAt = ts;
                out.add(Transition.RESET);
            }
        }
        if (level == 0) {
            if (l > 0) {
                level = l;
                raisedAt = ts;
                holdUntil = ts.plus(policy.hold(l));
                lastTrigger = ts;
                resetAt = null;
                acknowledged = false;
                out.add(Transition.CREATED);
            }
            return out;
        }
        if (l > level) {
            level = l;
            holdUntil = ts.plus(policy.hold(l));
            lastTrigger = ts;
            acknowledged = false;
            out.add(Transition.RAISED);
        } else if (l == level) {
            holdUntil = ts.plus(policy.hold(l));
            lastTrigger = ts;
            out.add(Transition.HOLD_EXTENDED);
        } else if (l > 0) {
            lastTrigger = ts;
            if (holdUntil == null || !ts.isBefore(holdUntil)) {
                level = l;
                holdUntil = ts.plus(policy.hold(l));
                out.add(Transition.LOWERED);
            } else {
                out.add(Transition.TRIGGERED);
            }
        }
        return out;
    }

    /** Marks the open warning as acknowledged; a later raise makes it active again. */
    public void acknowledge() {
        if (level > 0) {
            acknowledged = true;
        }
    }

    public boolean isOpen() {
        return level > 0;
    }

    public int level() {
        return level;
    }

    public Instant raisedAt() {
        return raisedAt;
    }

    public Instant holdUntil() {
        return holdUntil;
    }

    public Instant lastTrigger() {
        return lastTrigger;
    }

    public Instant resetAt() {
        return resetAt;
    }

    public boolean acknowledged() {
        return acknowledged;
    }

    /** Status of the warning row: active | acknowledged | reset (after a reset, before the next creation). */
    public String status() {
        if (level == 0) {
            return "reset";
        }
        return acknowledged ? "acknowledged" : "active";
    }
}
