# ML twin report (ml-twin)

Generated automatically by `mltwin.train` (spec 7.2). Each TSN section is rewritten when its model is retrained
(`POST /ml/train` or `python -m mltwin.train --tsn TSN-1 --synthetic`).

Method in short:
* target `theta_o` = hourly mean of the measured top-oil temperature; features (`mltwin/features.py`, the same function
  in training and streaming): `K_mean, K_max, theta_a, tap_pos, fans_on_share, hour_sin, hour_cos, doy_sin, doy_cos,
  K_mean_lag1..3, theta_a_lag1..3` (spec 7.1) plus `theta_o_phys`, the thermal state of the oil: the first-order
  IEC 60076-7 top-oil equation integrated minute by minute over the whole stream (ONAF constants while the fans are
  reported on, ONAN otherwise), hour mean; the first 4 h after a start or a gap > 3 h are skipped (warm-up)
  (docs/DECISIONS.md item 59);
* synthetic data: plant physics of the emulator (`mltwin/thermal.py` = `asutp-emulator/emulator/thermal.py`),
  minute simulation from 2025-01-01T00:00Z, noise N(0, 0.3) degC on TopOil, 0.5 % missing minute values filled by
  linear interpolation, hourly aggregation;
* models: `Ridge` and `LightGBM` (fallback `HistGradientBoosting`), both physics-informed hybrids
  (`mltwin/predict.py`): prior = `theta_o_phys`, plus the regressor on the residual `theta_o - prior`, whose
  inputs are clipped to their training range (no extrapolation at overload K = 1.3); selection by validation MAE.
  A fan failure shows because the fans are reported on (ONAF state) while the plant cools like ONAN;
* time split 70 / 15 / 15 % without shuffling; `FIT = mean(|E|) + 4 std(|E|)` and `sigma = std(E)` on validation;
* IEC 60076-7 comparison: the pure difference equations (ONAF passport constants, as diagnostics-service computes
  `THETA_O_CALC`) on the same minute inputs, averaged per hour;
* detection: labelled anomaly set (separate simulation) with `fan_failure` episodes (6-48 h, anomaly = 1) and
  `overload` episodes (K = 1.3 for 3 h, anomaly = 0). Level by spec 6.2 with the `ML_EXCEED_HOURS` rules.
  Recall = share of fan_failure episodes where the level reached >= 1 inside the episode; delay = hours from the
  episode start to the end of the first hour with level >= 1; false alarms = episodes of level >= 1 that start
  outside fan_failure episodes and their 12 h recovery tail (overload hours included), per 30 days of such hours.
* targets: recall >= 90 %, <= 1 false alarm per month, MAE <= 1.5 degC (not met values are marked **NOT MET**).

Known limitations (honest reading of the numbers below):
* the false-alarm target is **not met**: about 1.2 alarms per month are measurement noise. The synthetic plant
  follows the same equation as `theta_o_phys`, so the residual is almost only the N(0, 0.3) sensor noise averaged
  per hour (std of E about 0.04 degC); `FIT = mean(|E|) + 4 std(|E|)` of a half-normal |E| lies at about 3.2 sigma
  of E, and level 1 needs only one hour above FIT, which gives roughly one alarm a month by construction;
* overloads now cause only a few alarms a year (before `theta_o_phys`: almost one per overload episode);
* FIT (about 0.13 degC) reflects synthetic noise only; a model trained on real measurements gets its FIT from the
  real sensor and model errors.

<!-- BEGIN TSN-1 -->
## TSN-1

* model version: `v20261214204809` (Ridge hybrid), file `/models/TSN-1/v20261214204809.joblib`
* trained: 2026-12-14 20:48:10 UTC; data: synthetic, 365 days from 2025-01-01T00:00:00+00:00, seed 42
* periods: train 2025-01-01T04:00:00+00:00 .. 2025-09-13T12:00:00+00:00 (6129 h), validation 2025-09-13T13:00:00+00:00 .. 2025-11-07T06:00:00+00:00 (1314 h), test 2025-11-07T07:00:00+00:00 .. 2025-12-31T23:00:00+00:00 (1313 h)
* FIT = 0.127 degC, sigma = std(E) = 0.039 degC (validation); level thresholds (hours of |E| > FIT among the last 6): L1 >= 1, L2 >= 2, L3 >= 4, L4 >= 6, L4 also if |E| > 2 FIT

### Forecast accuracy (theta_o, degC)

| Model | Val MAE | Test MAE | Test RMSE | Test R2 |
| --- | --- | --- | --- | --- |
| Ridge hybrid (selected) | 0.031 | 0.031 | 0.039 | 1.0000 |
| LightGBM hybrid | 0.032 | 0.032 | 0.040 | 1.0000 |
| IEC 60076-7 difference equations (ONAF constants) | - | 4.142 | 4.294 | 0.8287 |

### Detection (labelled anomaly set)

| Metric | Value | Target | Status |
| --- | --- | --- | --- |
| Test MAE, degC | 0.031 | <= 1.5 | met |
| Recall of fan_failure episodes | 46/46 = 100.0 % | >= 90 % | met |
| False alarms per month | 1.41 (14 in 7141 h, of them 3 during/after overload) | <= 1 | **NOT MET** |
| False alarms per month outside overload episodes and their 12 h tail (informative) | 1.15 (11) | - | - |
| Detection delay, h (mean / median / max) | 1.0 / 1.0 / 1 | - | - |
| Overload episodes (label 0) | 15 | - | - |

False alarm starts: 2025-01-05T08:00:00+00:00, 2025-01-09T05:00:00+00:00, 2025-02-06T03:00:00+00:00, 2025-04-12T15:00:00+00:00, 2025-05-28T13:00:00+00:00, 2025-05-28T21:00:00+00:00, 2025-07-09T03:00:00+00:00, 2025-07-10T13:00:00+00:00, 2025-07-31T04:00:00+00:00, 2025-09-29T01:00:00+00:00, 2025-11-15T04:00:00+00:00, 2025-11-21T15:00:00+00:00, 2025-12-01T16:00:00+00:00, 2025-12-16T05:00:00+00:00

![forecast TSN-1](img/ml_TSN-1_forecast.png)

![residual TSN-1](img/ml_TSN-1_residual.png)
<!-- END TSN-1 -->

<!-- BEGIN TSN-2 -->
## TSN-2

* model version: `v20261214204110` (Ridge hybrid), file `/models/TSN-2/v20261214204110.joblib`
* trained: 2026-12-14 20:41:11 UTC; data: synthetic, 365 days from 2025-01-01T00:00:00+00:00, seed 42
* periods: train 2025-01-01T04:00:00+00:00 .. 2025-09-13T12:00:00+00:00 (6129 h), validation 2025-09-13T13:00:00+00:00 .. 2025-11-07T06:00:00+00:00 (1314 h), test 2025-11-07T07:00:00+00:00 .. 2025-12-31T23:00:00+00:00 (1313 h)
* FIT = 0.129 degC, sigma = std(E) = 0.040 degC (validation); level thresholds (hours of |E| > FIT among the last 6): L1 >= 1, L2 >= 2, L3 >= 4, L4 >= 6, L4 also if |E| > 2 FIT

### Forecast accuracy (theta_o, degC)

| Model | Val MAE | Test MAE | Test RMSE | Test R2 |
| --- | --- | --- | --- | --- |
| Ridge hybrid (selected) | 0.032 | 0.032 | 0.041 | 1.0000 |
| LightGBM hybrid | 0.033 | 0.032 | 0.041 | 1.0000 |
| IEC 60076-7 difference equations (ONAF constants) | - | 4.142 | 4.295 | 0.8289 |

### Detection (labelled anomaly set)

| Metric | Value | Target | Status |
| --- | --- | --- | --- |
| Test MAE, degC | 0.032 | <= 1.5 | met |
| Recall of fan_failure episodes | 42/42 = 100.0 % | >= 90 % | met |
| False alarms per month | 1.32 (13 in 7113 h, of them 2 during/after overload) | <= 1 | **NOT MET** |
| False alarms per month outside overload episodes and their 12 h tail (informative) | 1.17 (11) | - | - |
| Detection delay, h (mean / median / max) | 1.0 / 1.0 / 1 | - | - |
| Overload episodes (label 0) | 22 | - | - |

False alarm starts: 2025-01-17T06:00:00+00:00, 2025-01-24T14:00:00+00:00, 2025-01-29T05:00:00+00:00, 2025-03-07T00:00:00+00:00, 2025-03-17T12:00:00+00:00, 2025-07-18T15:00:00+00:00, 2025-07-19T23:00:00+00:00, 2025-07-22T13:00:00+00:00, 2025-09-24T09:00:00+00:00, 2025-10-08T07:00:00+00:00, 2025-10-16T22:00:00+00:00, 2025-11-18T20:00:00+00:00, 2025-12-16T17:00:00+00:00

![forecast TSN-2](img/ml_TSN-2_forecast.png)

![residual TSN-2](img/ml_TSN-2_residual.png)
<!-- END TSN-2 -->
