package ru.electroshop.monitoring.diagnostics.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import ru.electroshop.monitoring.common.model.ParameterCodes;
import ru.electroshop.monitoring.diagnostics.domain.MonitorSignal;
import ru.electroshop.monitoring.diagnostics.dto.MonitorSeriesDto;
import ru.electroshop.monitoring.diagnostics.dto.MonitorSnapshotDto;
import ru.electroshop.monitoring.diagnostics.dto.MonitorValueDto;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.EvidenceRow;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.LatestMinute;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.MinuteBucket;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.PassportRow;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.TimedValue;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.UnitRow;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.WarningCounts;
import ru.electroshop.monitoring.diagnostics.repository.WarningQueryRepository;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MonitorQueryServiceTest {
    static final Instant M = Instant.parse("2026-07-10T08:59:00Z");
    static final Instant MODEL_TO = Instant.parse("2026-07-10T09:00:00Z");

    MonitorRepository repo;
    ReferenceDataService refs;
    MonitorQueryService service;

    @BeforeEach
    void setUp() {
        repo = mock(MonitorRepository.class);
        refs = mock(ReferenceDataService.class);
        when(refs.thermalMethodId()).thenReturn(1);
        when(refs.mlMethodId()).thenReturn(2);
        // the repository returns the units in any order; rows come in natural order
        when(repo.units(anyString())).thenReturn(List.of(new UnitRow(10, "TSN-10", "T10", "B2"),
                new UnitRow(2, "TSN-2", "T2", "B1"), new UnitRow(1, "TSN-1", "T1", "B1")));
        when(repo.latestMinutes(any())).thenReturn(List.of(
                new LatestMinute(1, "TOP_OIL", M, 0, 0, 3, null, null, null),
                new LatestMinute(1, "I_HV", M, 1, 0, 0, 1924.5, 1924.5, null),
                new LatestMinute(1, "FANS_ON", M, 1, 0, 0, 1.0, 1.0, null),
                new LatestMinute(2, "TOP_OIL", M.minusSeconds(600), 1, 0, 0, 71.44, 71.44, null),
                new LatestMinute(10, "TOP_OIL", M, 1, 0, 0, 71.41, 71.41, null)));
        when(repo.latestCalc(any(), anyInt(), any())).thenReturn(List.of(
                new TimedValue(1, ParameterCodes.THETA_O_CALC, M, 69.7)));
        when(repo.passport(any(), any())).thenReturn(List.of(
                new PassportRow(1, "RATED_CURRENT_HV", 1924.5, Instant.parse("2012-06-01T00:00:00Z"), null, "passport"),
                new PassportRow(1, "RATED_POWER_MVA", 80, Instant.parse("2012-06-01T00:00:00Z"), null, "passport")));
        when(repo.warningCounts(any())).thenReturn(List.of(new WarningCounts(1, 600, 3, 3),
                new WarningCounts(10, 0, 1, 0)));
        service = new MonitorQueryService(repo, mock(WarningQueryRepository.class), refs);
    }

    private static Map<String, MonitorSnapshotDto.Row> byCode(MonitorSnapshotDto s) {
        Map<String, MonitorSnapshotDto.Row> m = new LinkedHashMap<>();
        s.rows().forEach(r -> m.put(r.equipmentId(), r));
        return m;
    }

    @Test
    void snapshotHasEveryRowInNaturalOrderWithCountsBeyondTheListLimit() {
        MonitorSnapshotDto s = service.snapshot(MonitorQueryService.parseFields("TOP_OIL,K,FANS_ON,RATED_POWER_MVA"));
        assertThat(s.total()).isEqualTo(3).isEqualTo(s.rows().size());
        assertThat(s.rows()).extracting(MonitorSnapshotDto.Row::equipmentId).containsExactly("TSN-1", "TSN-2",
                "TSN-10");
        assertThat(s.modelTo()).isEqualTo(MODEL_TO);
        assertThat(s.eventHour().from()).isEqualTo(Instant.parse("2026-07-10T08:00:00Z"));
        assertThat(s.warningsAvailable()).isTrue();
        Map<String, MonitorSnapshotDto.Row> rows = byCode(s);
        assertThat(rows.get("TSN-1").activeCount()).isEqualTo(600);   // > 500: aggregated, not from a list
        assertThat(rows.get("TSN-1").maxActiveLevel()).isEqualTo(3);
        assertThat(rows.get("TSN-2").activeCount()).isZero();
        assertThat(rows.get("TSN-10").acknowledgedCount()).isEqualTo(1);
        for (MonitorSnapshotDto.Row r : s.rows()) {
            assertThat(r.values()).containsOnlyKeys("TOP_OIL", "K", "FANS_ON", "RATED_POWER_MVA");
        }
        assertThat(rows.get("TSN-1").lastSampleTs()).isEqualTo(M);
        assertThat(rows.get("TSN-2").lastSampleTs()).isEqualTo(M.minusSeconds(600));
    }

    @Test
    void oilFallsBackToTheThermalEstimateWithSourceKey() {
        MonitorValueDto oil = byCode(service.snapshot(List.of(MonitorSignal.TOP_OIL))).get("TSN-1").values()
                .get("TOP_OIL");
        assertThat(oil.value).isEqualTo(69.7);
        assertThat(oil.source).isEqualTo("thermal");
        assertThat(oil.sourceKey).isEqualTo("THETA_O_CALC");
        assertThat(oil.reason).isEqualTo("no_measurement");
        assertThat(oil.quality).isEqualTo("valid");
        assertThat(oil.stale).isFalse();
        MonitorValueDto stale = byCode(service.snapshot(List.of(MonitorSignal.TOP_OIL))).get("TSN-2").values()
                .get("TOP_OIL");
        assertThat(stale.value).isEqualTo(71.44);
        assertThat(stale.source).isEqualTo("asutp");
        assertThat(stale.stale).isTrue();
    }

    @Test
    void kUsesTheEffectiveRatedCurrentAndFansAreBoolean() {
        Map<String, MonitorSnapshotDto.Row> rows = byCode(service.snapshot(List.of(MonitorSignal.K,
                MonitorSignal.FANS_ON, MonitorSignal.RATED_POWER_MVA)));
        assertThat((Double) rows.get("TSN-1").values().get("K").value).isEqualTo(1.0);
        assertThat(rows.get("TSN-1").values().get("FANS_ON").value).isEqualTo(true);
        MonitorValueDto rated = rows.get("TSN-1").values().get("RATED_POWER_MVA");
        assertThat(rated.value).isEqualTo(80.0);
        assertThat(rated.source).isEqualTo("passport");
        assertThat(rated.effectiveFrom).isEqualTo(Instant.parse("2012-06-01T00:00:00Z"));
        assertThat(rated.stale).isFalse();
        MonitorValueDto k2 = rows.get("TSN-2").values().get("K");
        assertThat(k2.value).isNull();
        assertThat(k2.reason).isEqualTo("no_measurement");
    }

    @Test
    void failedWarningReadGivesUnknownCountsNotZero() {
        when(repo.warningCounts(any())).thenThrow(new DataAccessResourceFailureException("down"));
        MonitorSnapshotDto s = service.snapshot(List.of(MonitorSignal.TOP_OIL));
        assertThat(s.warningsAvailable()).isFalse();
        assertThat(s.rows()).allSatisfy(r -> {
            assertThat(r.activeCount()).isNull();
            assertThat(r.acknowledgedCount()).isNull();
            assertThat(r.maxActiveLevel()).isNull();
        });
        assertThat(byCode(s).get("TSN-10").values().get("TOP_OIL").value).isEqualTo(71.41);
    }

    @Test
    void eventCountNeedsCoverage() {
        when(repo.eventCounts(any(), any(), any())).thenReturn(Map.of(2, 2));
        when(repo.eventCoverageMinutes(any(), any(), any())).thenReturn(Map.of(1, 60, 2, 30));
        Map<String, MonitorSnapshotDto.Row> rows = byCode(service.snapshot(List.of(MonitorSignal.EVENT_COUNT)));
        MonitorValueDto full = rows.get("TSN-1").values().get("EVENT_COUNT");
        assertThat(full.value).isEqualTo(0);              // confirmed zero: the feed worked all hour
        assertThat(full.quality).isEqualTo("valid");
        assertThat(full.ts).isEqualTo(Instant.parse("2026-07-10T08:00:00Z"));
        assertThat(full.to).isEqualTo(MODEL_TO);
        MonitorValueDto partial = rows.get("TSN-2").values().get("EVENT_COUNT");
        assertThat(partial.value).isEqualTo(2);
        assertThat(partial.quality).isEqualTo("partial");
        MonitorValueDto none = rows.get("TSN-10").values().get("EVENT_COUNT");
        assertThat(none.value).isNull();                  // never a fabricated zero
        assertThat(none.quality).isEqualTo("missing");
        assertThat(none.reason).isEqualTo("no_event_coverage");
    }

    @Test
    void noWatermarkKeepsCurrentReadingsUnavailable() {
        when(repo.latestMinutes(any())).thenReturn(List.of());
        MonitorSnapshotDto s = service.snapshot(List.of(MonitorSignal.THETA_H, MonitorSignal.RATED_POWER_MVA));
        assertThat(s.modelTo()).isNull();
        assertThat(s.eventHour()).isNull();
        MonitorSnapshotDto.Row r = byCode(s).get("TSN-1");
        assertThat(r.values().get("THETA_H").value).isNull();
        assertThat(r.values().get("THETA_H").quality).isEqualTo("unavailable");
        assertThat(r.values().get("RATED_POWER_MVA").value).isEqualTo(80.0);
    }

    @Test
    void mlEvidenceAndLegacyHours() {
        Instant h = Instant.parse("2026-07-10T07:00:00Z");
        when(repo.latestCalc(any(), anyInt(), any())).thenReturn(List.of(
                new TimedValue(1, "ML_PREDICTED", h, 69.98), new TimedValue(1, "ML_RESIDUAL_LEVEL", h, 3),
                new TimedValue(2, "ML_PREDICTED", h, 70.0), new TimedValue(2, "ML_RESIDUAL_LEVEL", h, 1)));
        when(repo.latestEvidence(any())).thenReturn(List.of(
                new EvidenceRow(1, h, "v7", 71.4, 69.98, 1.42, 0.79, 3, 4, 6, true)));
        when(repo.topOilHourMeans(any(), any())).thenReturn(List.of(
                new MonitorRepository.HourMean(2, h, 70.5)));
        Map<String, MonitorSnapshotDto.Row> rows = byCode(service.snapshot(List.of(MonitorSignal.ML_PREDICTED,
                MonitorSignal.E, MonitorSignal.ML_RESIDUAL_LEVEL, MonitorSignal.ML_EXCEED_HOURS)));
        Map<String, MonitorValueDto> v1 = rows.get("TSN-1").values();
        assertThat(v1.get("ML_PREDICTED").value).isEqualTo(69.98);
        assertThat(v1.get("ML_PREDICTED").modelVersion).isEqualTo("v7");
        assertThat(v1.get("ML_PREDICTED").to).isEqualTo(MODEL_TO.minusSeconds(3600));
        assertThat(v1.get("E").value).isEqualTo(1.42);
        assertThat(v1.get("ML_EXCEED_HOURS").value).isEqualTo(4);
        assertThat(v1.get("ML_EXCEED_HOURS").windowContinuous).isTrue();
        assertThat(v1.get("ML_RESIDUAL_LEVEL").value).isEqualTo(3);
        Map<String, MonitorValueDto> v2 = rows.get("TSN-2").values();
        assertThat(v2.get("ML_PREDICTED").provenance).isEqualTo("legacy");
        assertThat((Double) v2.get("E").value).isEqualTo(0.5, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(v2.get("E").derived).isTrue();
        assertThat(v2.get("ML_EXCEED_HOURS").value).isNull();   // a count is never inferred from the level
        assertThat(v2.get("ML_EXCEED_HOURS").reason).isEqualTo("no_data");
        assertThat(rows.get("TSN-10").values().get("E").reason).isEqualTo("ml_not_published");
    }

    @Test
    void unknownFieldIs400() {
        assertThatThrownBy(() -> MonitorQueryService.parseFields("TOP_OIL,DROP TABLE"))
                .isInstanceOfSatisfying(MonitorException.class, e -> {
                    assertThat(e.status().value()).isEqualTo(400);
                    assertThat(e.code()).isEqualTo("unknown_key");
                    assertThat(e.field()).isEqualTo("fields");
                    assertThat(e.getMessage()).doesNotContain("DROP TABLE");
                });
        assertThat(MonitorQueryService.parseFields(" TOP_OIL , TOP_OIL,")).containsExactly(MonitorSignal.TOP_OIL);
        assertThat(MonitorQueryService.parseFields("")).isEmpty();
    }

    @Test
    void minuteBucketQualityAndRestoredValue() {
        SeriesPlanner.ParsedWindow pw = new SeriesPlanner.ParsedWindow(0, "A", null, List.of(MonitorSignal.TOP_OIL),
                Instant.parse("2026-07-10T03:00:00Z"), Instant.parse("2026-07-10T03:17:00Z"), 300, 240);
        var slot = new MonitorQueryService.SeriesSlot(0, new SeriesPlanner.PlannedWindow(pw, new LinkedHashMap<>(
                Map.of(MonitorSignal.TOP_OIL, 300))), MonitorSignal.TOP_OIL, 300);
        Map<Instant, MinuteBucket> b = new HashMap<>();
        b.put(Instant.parse("2026-07-10T03:00:00Z"), new MinuteBucket(0, null, 5, 0, 0, 0, 70.0, 69.0, 71.0, 70.5,
                null, null));
        b.put(Instant.parse("2026-07-10T03:05:00Z"), new MinuteBucket(0, null, 3, 1, 1, 0, 72.0, 71.0, 73.0, 72.5,
                null, null));
        b.put(Instant.parse("2026-07-10T03:10:00Z"), new MinuteBucket(0, null, 0, 5, 0, 0, null, null, null, null,
                68.0, 68.2));
        List<MonitorSeriesDto.Point> p = MonitorQueryService.minutePoints(slot, b, null);
        assertThat(p).hasSize(4);
        assertThat(p.get(0).quality).isEqualTo("valid");
        assertThat(p.get(0).value).isEqualTo(70.0);
        assertThat(p.get(1).quality).isEqualTo("partial");
        assertThat(p.get(1).invalid).isEqualTo(1);
        assertThat(p.get(2).quality).isEqualTo("restored");
        assertThat(p.get(2).value).isNull();
        assertThat(p.get(2).restoredValue).isEqualTo(68.0);
        assertThat(p.get(3).quality).isEqualTo("missing");          // gap present as a bucket
        assertThat(p.get(3).ts).isEqualTo(Instant.parse("2026-07-10T03:15:00Z"));
        assertThat(p.get(3).to).isEqualTo(Instant.parse("2026-07-10T03:17:00Z")); // clipped to the window
        assertThat(p.get(3).expected).isEqualTo(2);
    }

    @Test
    void mlBucketsKeepVersionsApartAndEdgesEmpty() {
        Instant from = Instant.parse("2026-07-10T01:30:00Z");
        Instant to = Instant.parse("2026-07-10T09:00:00Z");
        SeriesPlanner.ParsedWindow pw = new SeriesPlanner.ParsedWindow(0, "A", null, List.of(MonitorSignal.E),
                from, to, 7200, 240);
        var slot = new MonitorQueryService.SeriesSlot(0, new SeriesPlanner.PlannedWindow(pw, new LinkedHashMap<>(
                Map.of(MonitorSignal.E, 7200))), MonitorSignal.E, 7200);
        Map<Instant, MonitorQueryService.MlHour> hours = new HashMap<>();
        for (int i = 1; i < 9; i++) {
            Instant h = Instant.parse("2026-07-10T00:00:00Z").plusSeconds(3600L * i);
            String version = i < 6 ? "v6" : "v7"; // version change at 06:00
            hours.put(h, new MonitorQueryService.MlHour(h, new EvidenceRow(1, h, version, 70.0, 69.0, 1.0 * i, 0.8,
                    1, 1, 6, true), false, null, null, null));
        }
        List<MonitorSeriesDto.Point> p = MonitorQueryService.mlPoints(slot, hours);
        // origin = whole UTC hour of from (01:00): [01,03) edge, [03,05), [05,07) across the change, [07,09)
        assertThat(p).extracting(x -> x.ts.toString()).containsExactly("2026-07-10T01:00:00Z",
                "2026-07-10T03:00:00Z", "2026-07-10T05:00:00Z", "2026-07-10T07:00:00Z");
        assertThat(p.get(0).edge).isTrue();
        assertThat(p.get(0).value).isNull();
        assertThat(p.get(1).value).isEqualTo(3.5);
        assertThat(p.get(1).modelVersion).isEqualTo("v6");
        assertThat(p.get(1).quality).isEqualTo("valid");
        assertThat(p.get(1).E).isNull();                 // no individual evidence in a 2-hour bucket
        assertThat(p.get(2).value).isNull();             // never one statistic across a version change
        assertThat(p.get(2).mixedVersions).isTrue();
        assertThat(p.get(2).modelVersion).isEqualTo("mixed");
        assertThat(p.get(2).reason).isEqualTo("ml_mixed_versions");
        assertThat(p.get(3).value).isEqualTo(7.5);
        assertThat(p.get(3).modelVersion).isEqualTo("v7");
        assertThat(p.get(3).edge).isNull();
    }

    @Test
    void severalVersionsOfOneHourResolveByTheRecordedPrediction() {
        Instant h = Instant.parse("2026-07-10T07:00:00Z");
        EvidenceRow a = new EvidenceRow(1, h, "v6", 71.0, 70.0, 1.0, 0.8, 2, 2, 6, true);
        EvidenceRow b = new EvidenceRow(1, h, "v7", 71.0, 70.5, 0.5, 0.8, 0, 0, 6, true);
        assertThat(MonitorQueryService.resolve(h, List.of(a, b), 70.5, 0.0, null).evidence()).isEqualTo(b);
        assertThat(MonitorQueryService.resolve(h, List.of(a, b), null, null, null).ambiguous()).isTrue();
        assertThat(MonitorQueryService.resolve(h, List.of(), 70.0, 2.0, null).legacy()).isTrue();
    }
}
