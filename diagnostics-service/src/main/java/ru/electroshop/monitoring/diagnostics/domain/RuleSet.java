package ru.electroshop.monitoring.diagnostics.domain;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Warning rules of one (equipment type, parameter): levels 1-4 with threshold, comparison, hold and reset hours.
 * Also the {@link WarningLevelState.LevelPolicy} of the parameter.
 */
public record RuleSet(String parameterCode, List<LevelRule> rules) implements WarningLevelState.LevelPolicy {

    private static final Duration DEFAULT_RESET = Duration.ofHours(24);

    public record LevelRule(int ruleId, int level, String comparison, double threshold, double holdHours,
                            double resetHours) {
        public boolean holds(double value) {
            return "<=".equals(comparison) ? value <= threshold : value >= threshold;
        }
    }

    public RuleSet {
        rules = rules.stream().sorted(Comparator.comparingInt(LevelRule::level)).toList();
    }

    /** Instantaneous level: highest level whose condition holds, 0 if none (or value null/NaN). */
    public int levelOf(Double value) {
        if (value == null || value.isNaN()) {
            return 0;
        }
        int l = 0;
        for (LevelRule r : rules) {
            if (r.holds(value) && r.level() > l) {
                l = r.level();
            }
        }
        return l;
    }

    /** The rule of the given level, or else the nearest lower level, or else the lowest one. */
    public Optional<LevelRule> ruleOf(int level) {
        LevelRule best = null;
        for (LevelRule r : rules) {
            if (r.level() <= level) {
                best = r;
            }
        }
        if (best == null && !rules.isEmpty()) {
            best = rules.get(0);
        }
        return Optional.ofNullable(best);
    }

    @Override
    public Duration hold(int level) {
        return ruleOf(level).map(r -> hours(r.holdHours())).orElse(Duration.ZERO);
    }

    @Override
    public Duration reset(int level) {
        return ruleOf(level).map(r -> hours(r.resetHours())).orElse(DEFAULT_RESET);
    }

    static Duration hours(double h) {
        return Duration.ofSeconds(Math.round(h * 3600));
    }
}
