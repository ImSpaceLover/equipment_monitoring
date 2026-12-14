package ru.electroshop.monitoring.diagnostics.domain;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.diagnostics.domain.WarningLevelState.Transition;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Spec 11: warning levels and hold times (lowering only after hold, full reset after 24 h, raise at once, ack). */
class WarningLevelStateTest {

    /** THETA_H rules of the seed: 110/113/116/120, hold 48/24/12/6 h, reset 24 h. */
    static final RuleSet THETA_H = new RuleSet("THETA_H", List.of(
            new RuleSet.LevelRule(1, 1, ">=", 110, 48, 24),
            new RuleSet.LevelRule(2, 2, ">=", 113, 24, 24),
            new RuleSet.LevelRule(3, 3, ">=", 116, 12, 24),
            new RuleSet.LevelRule(4, 4, ">=", 120, 6, 24)));

    static final Instant T0 = Instant.parse("2026-07-10T06:00:00Z");

    WarningLevelState s;

    @BeforeEach
    void setUp() {
        s = new WarningLevelState();
    }

    static Instant h(double hours) {
        return T0.plus(Duration.ofSeconds(Math.round(hours * 3600)));
    }

    List<Transition> at(double hours, double value) {
        return s.update(THETA_H.levelOf(value), h(hours), THETA_H);
    }

    @Test
    void instantaneousLevelFromRules() {
        assertThat(THETA_H.levelOf(109.99)).isZero();
        assertThat(THETA_H.levelOf(110.0)).isEqualTo(1);
        assertThat(THETA_H.levelOf(115.0)).isEqualTo(2);
        assertThat(THETA_H.levelOf(116.0)).isEqualTo(3);
        assertThat(THETA_H.levelOf(130.0)).isEqualTo(4);
        assertThat(THETA_H.levelOf(null)).isZero();
        RuleSet life = new RuleSet("REMAINING_LIFE_PCT", List.of(new RuleSet.LevelRule(9, 2, "<=", 10, 24, 24)));
        assertThat(life.levelOf(10.0)).isEqualTo(2);
        assertThat(life.levelOf(10.1)).isZero();
    }

    @Test
    void noWarningWithoutTrigger() {
        assertThat(at(0, 100)).isEmpty();
        assertThat(s.isOpen()).isFalse();
    }

    @Test
    void createsWarningWithHoldOfItsLevel() {
        assertThat(at(0, 111)).containsExactly(Transition.CREATED);
        assertThat(s.level()).isEqualTo(1);
        assertThat(s.status()).isEqualTo("active");
        assertThat(s.raisedAt()).isEqualTo(T0);
        assertThat(s.holdUntil()).isEqualTo(h(48));
    }

    @Test
    void raisesImmediately() {
        at(0, 111);
        assertThat(at(1.0 / 60, 121)).containsExactly(Transition.RAISED);
        assertThat(s.level()).isEqualTo(4);
        assertThat(s.holdUntil()).isEqualTo(h(1.0 / 60 + 6));
        assertThat(s.raisedAt()).isEqualTo(T0); // the same warning row
    }

    @Test
    void sameLevelExtendsHold() {
        at(0, 114);
        assertThat(at(5, 114.5)).containsExactly(Transition.HOLD_EXTENDED);
        assertThat(s.holdUntil()).isEqualTo(h(5 + 24));
    }

    @Test
    void lowersOnlyAfterHoldTime() {
        at(0, 121); // level 4, hold 6 h
        assertThat(at(1, 111)).containsExactly(Transition.TRIGGERED);
        assertThat(s.level()).isEqualTo(4);
        assertThat(at(5.99, 111)).containsExactly(Transition.TRIGGERED);
        assertThat(s.level()).isEqualTo(4);
        assertThat(at(6, 111)).containsExactly(Transition.LOWERED);
        assertThat(s.level()).isEqualTo(1);
        assertThat(s.holdUntil()).isEqualTo(h(6 + 48));
    }

    @Test
    void repeatedConditionDuringHoldPreventsLowering() {
        at(0, 117); // level 3, hold 12 h
        at(10, 117); // repeated: hold until 22 h
        assertThat(at(12, 111)).containsExactly(Transition.TRIGGERED);
        assertThat(s.level()).isEqualTo(3);
        assertThat(at(22, 111)).containsExactly(Transition.LOWERED);
        assertThat(s.level()).isEqualTo(1);
    }

    @Test
    void noTriggerDoesNotLowerButResetsAfter24h() {
        at(0, 121);
        assertThat(at(7, 100)).isEmpty(); // hold over, but l == 0: level kept until reset
        assertThat(s.level()).isEqualTo(4);
        assertThat(at(23.99, 100)).isEmpty();
        assertThat(s.isOpen()).isTrue();
        assertThat(at(24, 100)).containsExactly(Transition.RESET);
        assertThat(s.isOpen()).isFalse();
        assertThat(s.status()).isEqualTo("reset");
        assertThat(s.resetAt()).isEqualTo(h(24));
    }

    @Test
    void resetCountsFromLastTriggerOfAnyLevel() {
        at(0, 121);
        at(10, 111); // lower-level trigger during hold keeps the warning alive
        assertThat(at(30, 100)).isEmpty();
        assertThat(at(34, 100)).containsExactly(Transition.RESET);
    }

    @Test
    void newWarningAfterReset() {
        at(0, 111);
        at(24, 100);
        assertThat(at(25, 112)).containsExactly(Transition.CREATED);
        assertThat(s.raisedAt()).isEqualTo(h(25));
    }

    @Test
    void triggerAfterLongGapResetsThenCreates() {
        at(0, 121);
        assertThat(at(30, 111)).containsExactly(Transition.RESET, Transition.CREATED);
        assertThat(s.level()).isEqualTo(1);
        assertThat(s.raisedAt()).isEqualTo(h(30));
    }

    @Test
    void acknowledgeThenReRaiseMakesActive() {
        at(0, 111);
        s.acknowledge();
        assertThat(s.status()).isEqualTo("acknowledged");
        assertThat(at(1, 111)).containsExactly(Transition.HOLD_EXTENDED);
        assertThat(s.status()).isEqualTo("acknowledged");
        assertThat(at(2, 114)).containsExactly(Transition.RAISED);
        assertThat(s.status()).isEqualTo("active");
        assertThat(s.level()).isEqualTo(2);
    }

    @Test
    void acknowledgedWarningStillResets() {
        at(0, 111);
        s.acknowledge();
        assertThat(at(24, 90)).containsExactly(Transition.RESET);
        assertThat(s.status()).isEqualTo("reset");
    }

    @Test
    void restoredStateContinues() {
        s = WarningLevelState.restore(2, T0, h(24), T0, true);
        assertThat(at(1, 111)).containsExactly(Transition.TRIGGERED);
        assertThat(at(24, 111)).containsExactly(Transition.LOWERED);
        assertThat(s.level()).isEqualTo(1);
        assertThat(s.status()).isEqualTo("acknowledged");
    }

    @Test
    void mlResidualLevelRules() {
        RuleSet ml = new RuleSet("ML_RESIDUAL_LEVEL", List.of(
                new RuleSet.LevelRule(9, 1, ">=", 1, 48, 24), new RuleSet.LevelRule(10, 2, ">=", 2, 24, 24),
                new RuleSet.LevelRule(11, 3, ">=", 3, 12, 24), new RuleSet.LevelRule(12, 4, ">=", 4, 6, 24)));
        assertThat(s.update(ml.levelOf(0.0), T0, ml)).isEmpty();
        assertThat(s.update(ml.levelOf(1.0), h(1), ml)).containsExactly(Transition.CREATED);
        assertThat(s.update(ml.levelOf(3.0), h(2), ml)).containsExactly(Transition.RAISED);
        assertThat(ml.hold(3)).isEqualTo(Duration.ofHours(12));
        assertThat(ml.reset(3)).isEqualTo(Duration.ofHours(24));
    }
}
