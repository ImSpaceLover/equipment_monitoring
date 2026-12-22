# Decisions

Points not fixed by the spec (`docs/spec/SPEC.md`), resolved with the simplest option that does not
contradict it. The cross-service contract that follows from them is in `docs/DESIGN.md`.

## Repository, build, deployment

1. The repository root is the `monitoring/` directory of spec section 4.
2. Spring Boot 4.2.0 with Spring Cloud 2026.0.0 (the release train built for Boot 4.2), Java 21.
   Eclipse Milo 0.6.16 (stable client API), OpenPDF for PDF, Apache POI for DOCX.
3. Kafka values are plain JSON strings (String serializer, no type headers) so that Java and Python
   services exchange the same messages; Java DTO records live in `common`, Python uses Pydantic models.
4. One Kafka partition per topic (single broker, ordering per equipment is preserved trivially).
5. `docker compose up --build` works without a `.env` file: every variable has a default in
   `docker-compose.yml`; `.env.example` lists them. `DEMO_MODE` defaults to `true` (demo stand).
6. Spring images are built by one multi-stage Dockerfile per service (context = repo root, Maven -> JRE 21).
   Health checks use bash `/dev/tcp` against `/actuator/health`, so the JRE image needs no extra packages.
7. Building behind an HTTPS proxy is supported but optional: `deploy/certs/*.crt` are trusted at build
   time and `deploy/docker-compose.proxy.yml` passes `HTTPS_PROXY`.
8. One-shot containers (`flyway`, `kafka-init`) have a trivial health check; services wait for them with
   `service_completed_successfully`.

## Database

9. `V1__schema.sql` and `V2__timescale.sql` are used unchanged. V2 sets `search_path` to `monitoring` and
   calls TimescaleDB functions without a schema, while the `timescale/timescaledb` image pre-installs the
   extension into `public`, so V2 fails as is. Fix without editing V2: a Postgres init script
   (`db/init`) drops the pre-installed extension and a Flyway callback (`db/callbacks/beforeEachMigrate.sql`)
   creates it inside schema `monitoring` right after V1. Flyway's history table is kept in `public`, because
   V1 drops and recreates schema `monitoring`.
10. The schema has no column for password hashes; `V3__seed.sql` adds `app_user.password_hash` (BCrypt).
11. Extra parameters seeded besides those listed in spec section 9: `EVENT` (OPC UA Event string),
    `THETA_O_CALC`, `REMAINING_LIFE_PCT`, `ML_PREDICTED`, `ML_RESIDUAL_LEVEL`, `ML_EXCEED_HOURS`, the IEC 60076-7
    constants and ratings as passport parameters (`R`, `DELTA_THETA_OR`, `H_GR`, `X`, `Y`, `K11`, `K21`, `K22`,
    `TAU_O`, `TAU_W`, `DT_MIN`, `REFERENCE_LIFE_H`, `INITIAL_WEAR_MIN`, `RATED_CURRENT_HV`, ...), and the test
    condition parameters `INSULATION_TEMP`, `AIR_HUMIDITY`. Everything stays row-based (`parameter`,
    `equipment_parameter`, `parameter_value`).
12. Warning levels for the hot spot: 110 / 113 / 116 / 120 degC (level 4 = limit 120); top oil: 95 / 98 / 101 / 105 degC.
    Hold times per level 48 / 24 / 12 / 6 h, reset 24 h, as in spec 5.5.
13. "Remaining life below 10 %" is a rule on `REMAINING_LIFE_PCT <= 10` (level 2), so it follows the
    engineer-editable reference life.
14. The thresholds of the ML residual level (number of hours above FIT among the last 6: 1 / 2 / 4 / 6) are
    rows of `rule` for parameter `ML_EXCEED_HOURS` (spec 6.2: "store in rule"). Warnings on the ML level use
    the separate `ML_RESIDUAL_LEVEL >= 1..4` rules.
15. `channel.max_delay_s` is seeded as 9 s so that a communication loss is reported not later than 10 s;
    the `Event` channel changes only on events and has one day.
16. Plausibility ranges of test results ("values within the admissible range of units") are `validity_rule`
    rows of the test parameters; `test_norm` holds the norms, whose violation is informative and does not block
    approval.
17. Seed schedule dates are relative to the migration date: TSN-1 insulation test due in 7 days, TSN-2 overdue
    by 5 days.

## Time

18. The emulator runs a model clock (`MODEL_START + elapsed * TIME_SCALE`); all telemetry carries model time.
    Thermal calculation, ML hours, warning hold/reset periods are evaluated in model time, so that with
    `TIME_SCALE=60` one wall minute is one model hour (spec: "ML once per minute in demo"). Communication
    supervision, audit, protocols, reports and work orders use wall time.
19. In demo mode the model clock starts on 2026-07-10 06:00 UTC: in winter the `overload` scenario
    (K = 1.3) cannot reach 110 degC with the given constants (ambient -10 degC gives about 95 degC), in July it
    reaches about 120 degC within the 3 model hours.
20. The emulator ambient temperature: seasonal wave (mid-January -10, mid-July +25 degC) + diurnal wave
    +-5 degC (maximum at 15:00) + N(0, 0.2) noise. Tap position follows the load (simple regulator).

## Interfaces

21. `equipmentId` in Kafka messages, REST paths and WebSocket topics is the equipment code (`TSN-1`).
22. `telemetry.raw` has an optional `text` field for String signals (the `Event` JSON); other messages have
    a few optional extension fields (see DESIGN.md §7).
23. The gateway also routes `/api/audit/**`, `/api/admin/**` (auth-service) and `/api/emulator/**`
    (emulator, for the `/demo` page), which the spec route list does not mention.
24. The browser passes the JWT to the WebSocket as `?token=` (browsers cannot set headers on WebSocket).
25. Backups: auth-service writes a request file into the `backups` volume; a sidecar container
    `backup-agent` (TimescaleDB image, same `pg_dump` version as the server) performs `pg_dump` (spec 5.8 allows
    a separate container or sidecar).

## asutp-emulator

26. Model ticks happen at scheduled wall seconds, so source timestamps are whole multiples of TIME_SCALE
    seconds (whole model minutes in demo); a lagging loop catches up. The model clock starts at MODEL_START
    when the OPC UA server is up. RNG seeds: TSN-1 = 101, TSN-2 = 202.
27. Scenario YAML fields: `name`, `description`, `type`, `duration` (model hours; null = until stopped;
    0 = one-shot), optional `duration_wall_s`, `parameters`. Starting an active scenario restarts its timer.
28. overload: K = 1.3 for 3 model h; fan_failure: 12 model h or until stopped; sensor_freeze: 2 model h,
    freezes the last published TopOil; spike and short_circuit are one-shot on the next written sample.
29. comm_loss stops writing all variables of the selected TSN (both when `tsn` is omitted) for 120 wall
    seconds or until stopped; the physics keeps running. One-shot effects started during it wait for its end.
30. Published values are rounded (I_HV 0.01 A, U_LV 0.001 kV, temperatures 0.01 degC). No scenario writes a
    Bad StatusCode (none requires it); the OPC status check in processing is covered by unit tests.

## ml-twin

31. The top-oil model is physics-informed: a first-order IEC 60076-7 top-oil prior built only from the
    spec features (ONAF/ONAN blended by `fans_on_share`, driven by `theta_a + steady_rise(K)` over the current
    and the 3 lagged hours) plus Ridge or LightGBM fitted on the residual with the prior as an extra input.
    A pure tree model reached MAE 0.18 degC but detected only 41 % of fan failures (trees saturate at K = 1.3).
    Superseded by item 59 (thermal state instead of the lag-based prior).
32. Synthetic data start on 2025-01-01T00:00Z; RNG `default_rng([seed, crc32(tsn), stream])`, so each TSN
    and the anomaly set are separate simulations. 0.5 % missing minute values on all 5 signals, filled by
    linear interpolation. Anomaly set: fan_failure 6-48 h and overload K = 1.3 for 3 h, separated by 2.5-8
    days of normal operation.
33. Detection metrics: recall = level >= 1 inside the episode; delay = to the end of the first alarmed hour;
    false alarms = level >= 1 runs starting outside fan_failure and its 12 h recovery tail, per 720 such hours.
34. An hour is used only with >= 30 minutes of I_HV and AMBIENT; an hour without a valid TOP_OIL emits no
    `ml.residual`. A model-time jump back of more than 6 h resets the streaming state.
35. `ml_model.train_from/train_to` span the whole data used; version `vYYYYmmddHHMMSS`. At startup the
    service also retrains when the active model file is missing (e.g. an empty `ml-models` volume).

## diagnostics-service

36. A hold-time extension at the same level is stored every minute but published (Kafka `alerts`, WebSocket)
    only on create, raise, lower, reset and acknowledgement. Without any trigger the level is not lowered; the
    warning stays until the 24 h reset. A trigger after a data gap longer than reset_hours resets the old
    warning and opens a new one.
37. An ML warning has source `ml` with the active ML_TOPOIL model; if none exists it falls back to source
    `rule`. `rule_id` is always the rule of the current level. Acknowledgement time is wall time.
38. A measured TOP_OIL is carried over minutes without a TOP_OIL message for at most 5 model minutes, then the
    calculated temperature is used. Gaps up to 1440 minutes are stepped with the last inputs (wear counted,
    values not stored); longer gaps restart from steady state. After a restart already counted minutes are not
    added to L again.
39. Invalid passport constants (including dt >= tau_w/2) stop the service at startup; on a periodic reload the
    previous constants are kept and an error is logged.
40. "Full calculation" keeps 48 model hours of step details in memory; older minutes are rebuilt from stored
    values with dth1/dth2 taken as steady state (stated in the response).

## test-service and report-service

41. Validation remarks have no table in the schema. They are kept in memory, in the audit event
    `PROTOCOL_VALIDATION` (details = the whole callback body, read back from `audit_log` after a restart) and,
    failing both, rebuilt from invalid `test_result` reasons, conditions vs `test_condition` and the instrument
    verification date. If the check result is unknown at approval, approve answers 409 and re-sends `tests.results`.
42. `tests.results` and audit events are sent after the DB commit. TEST_CONDITIONS / INSTRUMENT_VERIFICATION
    remarks invalidate all results of the protocol, UNIT_RANGE only the named one.
43. Protocol numbers `П-<year>-<NNNN>`; a revision keeps the number with revision + 1 and `previous_id`; the
    original stays `needs_fix`.
44. Schedule check: a one-minute tick, acting every minute in demo mode, otherwise at startup and daily after
    06:00. The same item/kind is re-published at most every 10 minutes (demo) or 20 hours.
45. A report stores a JSON snapshot of its content at creation (`report.file_path`, volume `reports` mounted at
    `/data/reports`; a missing snapshot is recomputed from the database); status, approval and work
    orders are read live. `period_from/to` hold the wall-time period; with `lastModelDay` (or no dates) the
    model-time sections use the latest model day in `calc_value`. Every section states its time base.
46. Recommendations: warning level >= 3 -> extra tests of all test types of the unit; ML warning -> check the
    cooling system; overdue tests -> carry them out; otherwise normal operation.
47. PDF and DOCX share one A4 landscape layout, timestamps in Moscow time (UTC+3); PDF embeds DejaVu Sans from the classpath.
48. api-gateway accepts WebSocket upgrades from any Origin (`WS_ALLOWED_ORIGIN_PATTERNS`, default `*`): `/ws` is
    authenticated by the JWT in `?token=`, never by a cookie, so a foreign page cannot open it with the user's
    rights. Spring Cloud Gateway otherwise allows only the same origin, which breaks the UI behind nginx (Host
    without the port) and the Vite dev server. The acceptance script sends the UI's Origin to cover this.
49. api-gateway answers 503 `{"error":"SERVICE_UNAVAILABLE"}` when an upstream service cannot be reached
    (connection refused, unknown host, connect timeout) instead of Spring Boot's generic 500.

## Changes after acceptance

50. A fifth role `DEMO` («Демонстрация сценариев») and a fifth demo user `demo` / `demo` are added by
    `V4__demo_role.sql` (V1-V3 stay unchanged; V3 is already applied on existing databases). Deviation from the
    spec, which names 4 roles and 4 demo users: starting emulator scenarios is a demonstration function, not
    a task of the electroshop engineer, so `/api/emulator/**` is allowed to `DEMO` (and `ADMIN`) only.
    `DEMO` reads `/api/diagnostics/**` and `/ws` (TSN cards, histories, warnings, explanations) like every role,
    but cannot acknowledge warnings or change rules (`@PreAuthorize` of diagnostics-service) and has no access
    to the other services. auth-service reads roles from the table, so no code lists the roles.
51. `GET /api/admin/system` is answered by api-gateway itself (an annotated controller is matched before the
    gateway routes, so the `/api/admin/**` route to auth-service does not take it). It calls the health
    endpoints of all 8 upstreams concurrently (`/actuator/health` of the Spring services, `/health` of ml-twin
    and the emulator) with a 2 s connect/response timeout; UP = any 2xx answer, DOWN otherwise (with `error`).
52. Generated documents (report PDF/DOCX, protocol PDF) show equipment codes as `ТСН-1`/`ТСН-2`
    (`common.model.EquipmentNames`), units in Russian (`common.model.Units`), statuses, failure states and
    validation reasons in words; codes stay unchanged in the database, Kafka and the REST APIs.
53. `GET /api/collector/failures?equipmentId` returns the failures of the unit's channels and the connection
    failures without a channel of a connection that serves the unit; failures of other services
    (storage/other without a channel) are not tied to a unit and appear only without `equipmentId`.
54. ML history over long ranges is bucketed like the thermal history (<= ~2000 points, at least 1 h): mean of
    the prediction and the measured oil temperature, the highest `level` within the bucket.
55. The UI shows codes in words through one dictionary (`frontend/src/utils/labels.ts`): equipment codes
    `TSN-n` as `ТСН-n`, parameter codes by name and unit, statuses, laboratories, audit actions, roles,
    model versions as their training time. JSON views of reports and audit details use the same dictionary and
    hide technical ids. Unknown codes fall back to a humanised form instead of being hidden.
56. «Полный расчёт» renders each step of IEC 60076-7 as formula, substituted values and result. The result shown
    is the server value; the browser recomputes the step from the same inputs only to check it and marks a
    mismatch, so a display bug cannot silently change a number.
57. «История оборудования» filters warnings and ASU TP events by the selected model-time period; protocols, work
    orders and I&C failures carry wall-clock dates and are listed completely, because the two clocks cannot be
    put on one axis while the emulator runs accelerated.
58. For ML warnings `value` and `setpoint` are the residual level (0-4), not a temperature; the UI marks them as
    «ур. n» and explains the ML outputs (prediction, measurement, E, FIT, level) wherever they are shown.
59. Deviation from spec 7.1 (fixed 15 features): ml-twin adds one feature, `theta_o_phys`, the thermal state
    of the oil. It is the first-order IEC 60076-7 top-oil equation integrated minute by minute over the whole
    stream (ONAF constants while the fans are reported on, ONAN otherwise; the scheme of `thermal.py`), averaged
    per hour, and it is the prior of the hybrid model. Reason: with only 3 hourly lags the model could not know
    how hot the oil still was after an overload and raised level-4 warnings 1-6 h after it (acceptance run: a
    46 min overload of TSN-1 gave E = -4.05 degC and level 4 two hours later). The same function builds the
    feature in training and streaming; streaming carries the state (`features.PhysState`) from hour to hour.
    After a start or a gap > 3 h the state starts from the measured top-oil temperature (steady state only
    without a valid measurement) and the hours of the first 4 h are skipped (warm-up). A steady-state start was
    tried first: the live pipeline receives its first minute about 1 h after the emulator starts, while the
    morning load still rises, so the guess was 3.9 degC off and 10 % of it (0.4 degC, three times FIT) was left
    after the warm-up. A fan failure still shows: the fans are reported on, so the state uses ONAF while the plant
    cools like ONAN. The inputs of the learned correction are clipped to their training range, because the
    linear Ridge correction extrapolated to about -0.1 degC at K = 1.3. Models of the 15-feature generation are
    retrained at start-up. Result (synthetic, seed 42): test MAE 0.06 -> 0.03 degC, recall 100 %, false alarms
    2.3 -> 1.4 per month (TSN-1), overload-related 15 -> 3 per year.
    False-alarm plan, step 2: four candidate features were implemented in `build_features` for both paths
    (`dK_1h` = K_mean - K_mean_lag1, `dtheta_a_1h` = theta_a - theta_a_lag1, `K_sq_mean` = mean of K^2 per
    hour, `theta_o_phys_end` = the state at the last minute of the hour) and ablated with the multi-seed
    harness (2 TSN x seeds 42-51 x 365 days, pooled over 20 runs; acceptance: pooled rate decreases,
    validation MAE not +5 % worse):

    | feature set | pooled rate /month | val MAE, degC | decision |
    | --- | --- | --- | --- |
    | 16 features (current) | 1.145 | 0.03176 | — |
    | + `dK_1h` | 1.145 | 0.03176 | rejected: no change (a linear combination of K_mean, K_mean_lag1) |
    | + `dtheta_a_1h` | 1.145 | 0.03176 | rejected: no change (a linear combination of theta_a, theta_a_lag1) |
    | + `K_sq_mean` | 1.155 | 0.03177 | rejected: rate +0.9 % |
    | + `theta_o_phys_end` | 1.255 | 0.03177 | rejected: rate +9.6 % |
    | all four together | 1.260 | 0.03178 | rejected: rate +10.1 % |

    None decreased the pooled rate, so all were removed and the feature list stays at the 16 columns above.
    Reason (plan section 0.3): after `theta_o_phys` the residual is almost only the N(0, 0.3) sensor noise —
    overload-related false alarms are already ~1 per year — and no input can average the noise away; the last
    three candidates only gave the correction more freedom to fit it. The target of <= 1 false alarm per month
    is therefore still not met (1.145 overall, 90 % CI 1.02-1.28); the threshold mode (step 3 of the plan) is
    the remaining lever. The feature-subset parameter of `train.fit_and_evaluate` / `evaluate.evaluate` (the
    ablation harness) is kept for future feature work.
60. Deviation from spec 7.1 (threshold `FIT = mean(|E|) + 4 std(|E|)` on the validation residuals): ml-twin
    offers an optional calibrated threshold. `ML_FIT_MODE=spec` (the default) keeps the spec formula exactly;
    `ML_FIT_MODE=calibrated` fits a GPD (peaks over threshold) to the upper tail of |E| and takes the quantile
    that corresponds to `ML_TARGET_FA_PER_MONTH` (default 0.5) exceedances per month, floored at the spec FIT so
    the calibrated threshold is never lower than the spec one. Every model stores both thresholds (`fit` = the
    active mode, `fit_spec`, and the calibration parameters); `GET /ml/model` exposes `fitMode`, `fitSpec` and
    `detectionByMode` (recall, delay, false alarms per month for each mode); the retrain dialog and
    `POST /ml/train {fitMode}` pick the mode per training. Reason (plan section 0.3): with Gaussian errors the
    spec formula sits at about 3.2 sigma of E, which is 0.00133 exceedances per hour, i.e. about 0.96 false
    alarms per 720 h independent of how accurate the model is — the spec formula alone cannot meet the <= 1 per
    month target. Measured (2 TSN x 10 seeds x 365 days, pooled): spec 1.14/month (90 % CI 1.02-1.28),
    calibrated 0.89/month (90 % CI 0.79-1.01), recall 100 % and the same delay in both modes; the calibrated
    point estimate meets the <= 1 target but its upper CI still touches 1.0 and the 0.5/month target is not
    reached (the GPD tail extrapolation from ~1300 validation hours underestimates the needed quantile).
    Alternative rejected: changing the level rule (level 1 only from 2 of 6 hours above FIT) — it would lower
    the rate but slow detection and delay warnings; the calibrated threshold lowers the rate without touching
    detection. The default stays `spec` so the documented spec behaviour is unchanged unless explicitly enabled.
61. ML evidence (Cobalt spec 05): ml-twin adds the optional fields `exceedCount`, `windowSize` and
    `windowContinuous` to `ml.residual` (the count already computed by `compute_level`; the level rule is
    unchanged). diagnostics-service stores every result in the new table `ml_evidence` (key equipment, model
    hour, model version; `ON CONFLICT DO NOTHING`, so a Kafka replay changes nothing) in the same transaction as
    the `calc_value` rows. The migration is `V6__ml_evidence.sql`, not `V5__...` as the spec names it, because
    V5 (`V5__ml_fit_mode.sql`) already exists. Messages of older producers are stored with `NULL` count / window
    (unknown, never inferred from the level). Reason: the monitor must show the count behind a level and the
    model version of each hour; storing them atomically with `calc_value` prevents an hour that exists in one
    table but not the other.
62. The warning evaluation of an ML result runs after (and independently of) that storage transaction: if the
    storage fails the warning is still evaluated, the failure is logged and counted
    (`ThermalService.mlStoreFailures()`), and the warning has no evidence link. `warning.evidence_hour` /
    `evidence_model_version` link an ML warning to its `ml_evidence` row; they are set when the warning is
    created, raised or lowered, and kept when the hold is only extended (the evidence that caused the level).
63. `windowContinuous` is true only when the level window holds exactly six observations whose model hours are
    consecutive (no gap); a shorter (warm-up or after a gap) window is false.
64. Monitor watermark `modelTo` = latest sampled minute of any non-EVENT channel of the accessible TSN + 1 minute
    (model time, emulator `TIME_SCALE`, decision 18); `null` without measurements, and then current cells are
    `unavailable` while the history remains reachable through `extents` (series are bounded by the latest
    extent instead). Staleness: minute data older than two nominal periods (120 s), an ML hour when the next
    hour is more than 15 model minutes overdue. The snapshot `eventHour` is the last completed model hour before
    `modelTo`.
65. Event coverage of `EVENT_COUNT` comes from the collector heartbeat in model time — minutes with at least one
    measurement sample from any channel of the unit on the ASU TP connection of its EVENT channel — and not from
    `comm_session`. Reason: `comm_session` is written in wall time (`Instant.now()`) while events, measurements
    and buckets are in model time; under `TIME_SCALE` a wall-clock session can never cover a model hour. No
    coverage gives `null` (`missing`, `no_event_coverage`), never a fabricated zero; partial coverage gives the
    count with `quality: partial` and the covered / expected minutes.
66. Monitor buckets: minute data is first classified per minute (valid = at least one valid sample, else
    restored, else invalid), then grouped with `time_bucket(step, minute, origin => from)` so buckets start at the
    window start; statistics are over the minute means of valid samples, counts are minutes. A bucket with only
    restored data has `value: null` and the restored mean as `restoredValue` (restored values are never drawn as
    measurements); the snapshot shows a restored-only latest minute as the restored mean with
    `quality: restored`. `K` uses the `RATED_CURRENT_HV` effective at each minute (the denominator changes with
    the passport history). ML series use whole UTC hours (step >= 1 h, origin = hour of `from`); a bucket
    reaching outside the window is an `edge` with no value, and a bucket spanning two model versions has no
    statistic (`mixedVersions`).
67. ML hours published before `ml_evidence` existed are shown from `calc_value` with `provenance: legacy`: `E`
    is derived from the measured hour mean minus the prediction (`derived: true`) and `ML_EXCEED_HOURS` stays
    unknown. When several model versions published the same hour, the row whose prediction matches the one in
    `calc_value` is used; if that is still ambiguous the value is `unavailable` (`ml_mixed_versions`).
68. Monitor API errors are `{code, message, field, correlationId}` with fixed codes (400 `malformed_request`,
    `invalid_request`, `unknown_key`, `invalid_cursor`; 404 `unknown_equipment`; 422 `invalid_window`,
    `invalid_resolution`, `too_many_points`, `too_many_series`; 403 `forbidden`; 503 `data_unavailable`; 500
    `internal_error`), handled only for `MonitorController` so the existing endpoints keep their error format.
    Warning counts and each series source group run under a savepoint inside the one read-only REPEATABLE READ
    transaction: a failing part becomes `warningsAvailable: false` (counts `null`) or a per-series error
    (`unavailable`, retryable) instead of failing the whole response. Rate limiting (429) is not implemented.
69. Access to `/api/diagnostics/monitor/**` is ENGINEER and ADMIN only, at the gateway (a rule placed before the
    broad `/api/diagnostics` rule, which keeps every other diagnostics path, e.g. the operator acknowledgement,
    unchanged) and again in the service (`@PreAuthorize` on the controller).
