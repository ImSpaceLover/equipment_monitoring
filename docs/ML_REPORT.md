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
* the false-alarm target is **not met in the default (spec) mode**: 1.14 alarms per month pooled over 20 runs
  (90 % CI 1.02-1.28, see «Multi-seed evaluation»); they are measurement noise. The synthetic plant
  follows the same equation as `theta_o_phys`, so the residual is almost only the N(0, 0.3) sensor noise averaged
  per hour (std of E about 0.04 degC); `FIT = mean(|E|) + 4 std(|E|)` of a half-normal |E| lies at about 3.2 sigma
  of E, and level 1 needs only one hour above FIT, which gives roughly one alarm a month by construction.
  The opt-in calibrated threshold (`ML_FIT_MODE=calibrated`, DECISIONS 60 — a deviation from the spec formula)
  brings the pooled rate to 0.89 per month (90 % CI 0.79-1.01) with recall 100 % and the same delay, but its
  upper CI still touches 1.0;
* overloads now cause only a few alarms a year (before `theta_o_phys`: almost one per overload episode);
* FIT (about 0.13 degC) reflects synthetic noise only; a model trained on real measurements gets its FIT from the
  real sensor and model errors.



<!-- BEGIN TSN-1 -->
## TSN-1

* model version: `v20261218175001` (Ridge hybrid), file `C:\Users\SpaceLover\Desktop\personal_proj\equipment_monitoring\ml-twin\models\TSN-1\v20261218175001.joblib`
* trained: 2026-12-18 17:50:01 UTC; data: synthetic, 365 days from 2025-01-01T00:00:00+00:00, seed 42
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

### Threshold modes

| Mode | FIT, degC | false alarms /month | recall | mean delay, h |
| --- | --- | --- | --- | --- |
| spec (active) | 0.127 | 1.41 | 100.0 % | 1.0 |
| calibrated | 0.140 | 0.20 | 100.0 % | 1.0 |

Calibrated threshold: GPD peaks over threshold for a target of 0.5 false alarms per month, method `gpd`, xi = -0.114, beta = 0.020, u = 0.064. It is a deviation from the spec formula and never lower than it.

![forecast TSN-1](img/ml_TSN-1_forecast.png)

![residual TSN-1](img/ml_TSN-1_residual.png)
<!-- END TSN-1 -->

<!-- BEGIN TSN-2 -->
## TSN-2

* model version: `v20261218175015` (Ridge hybrid), file `C:\Users\SpaceLover\Desktop\personal_proj\equipment_monitoring\ml-twin\models\TSN-2\v20261218175015.joblib`
* trained: 2026-12-18 17:50:15 UTC; data: synthetic, 365 days from 2025-01-01T00:00:00+00:00, seed 42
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

### Threshold modes

| Mode | FIT, degC | false alarms /month | recall | mean delay, h |
| --- | --- | --- | --- | --- |
| spec (active) | 0.129 | 1.32 | 100.0 % | 1.0 |
| calibrated | 0.139 | 0.40 | 100.0 % | 1.0 |

Calibrated threshold: GPD peaks over threshold for a target of 0.5 false alarms per month, method `gpd`, xi = -0.178, beta = 0.023, u = 0.064. It is a deviation from the spec formula and never lower than it.

![forecast TSN-2](img/ml_TSN-2_forecast.png)

![residual TSN-2](img/ml_TSN-2_residual.png)
<!-- END TSN-2 -->
<!-- BEGIN MULTI_SEED -->
## Multi-seed evaluation

`python -m mltwin.evaluate` — 365 days per seed, seeds 42-51, generated 2026-12-18T16:28:30Z. Pooled rate = total false alarms / (clean hours / 720); 90 % CI is the Poisson interval.

### spec threshold

| TSN | seeds | false alarms | clean hours | pooled rate /month | 90 % CI | pooled recall | mean delay, h | MAE mean / max, °C | FIT mean, °C | seeds with rate ≤ 1.0 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| TSN-1 | 10 | 119 | 71653 | 1.20 | 1.02…1.39 | 100.0 % | 1.0 | 0.032 / 0.033 | 0.127 | 3/10 |
| TSN-2 | 10 | 109 | 71771 | 1.09 | 0.93…1.28 | 100.0 % | 1.0 | 0.032 / 0.033 | 0.129 | 4/10 |
| overall | 20 | 228 | 143424 | 1.14 | 1.02…1.28 | 100.0 % | 1.0 | 0.032 / 0.033 | 0.128 | 7/20 |

### calibrated threshold

| TSN | seeds | false alarms | clean hours | pooled rate /month | 90 % CI | pooled recall | mean delay, h | MAE mean / max, °C | FIT mean, °C | seeds with rate ≤ 1.0 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| TSN-1 | 10 | 93 | 71653 | 0.93 | 0.78…1.11 | 100.0 % | 1.0 | 0.032 / 0.033 | 0.132 | 5/10 |
| TSN-2 | 10 | 85 | 71771 | 0.85 | 0.71…1.02 | 100.0 % | 1.0 | 0.032 / 0.033 | 0.134 | 6/10 |
| overall | 20 | 178 | 143424 | 0.89 | 0.79…1.01 | 100.0 % | 1.0 | 0.032 / 0.033 | 0.133 | 11/20 |
<!-- END MULTI_SEED -->
<!-- BEGIN ETT -->
## Real-data check (ETT)

`mltwin.ett_check` on the ETDataset (ETT-small, ETDataset (Zhou et al., Informer, AAAI 2021), ETT-small), generated 2026-12-18 17:49:33 UTC; injected fan-failure signatures: 20.

The ETDataset has no ambient temperature, fan status, tap position or rated current, so theta_a is a constant 20 degC (and, as a sensitivity run, a seasonal sine), fans are taken as always on and K is a load factor normalised by the 99th percentile of |HUFL| in unknown units. The test part carries no labels, so every alarm run is counted as a false alarm and the rate is an upper bound. FIT is expected to be far wider than on the synthetic plant (real sensor and model error, wrong physics constants, missing ambient); that is the point of the check: it shows what to expect on the plant's own archive. Because the real-data FIT is wide (tens of degC), the injected +5 degC fan-failure signature can sit below it and not raise the level, so the injected recall here is low by construction and is **not** a verdict on detection: on real data the false-alarm rate and the width of FIT are the numbers to watch, and a real fault must exceed the plant's own noise to alarm.

### ETTh1 (17420 rows, 2016-07-01 00:00:00+00:00 .. 2018-06-26 19:00:00+00:00)

| theta_a | fit mode | MAE, degC | FIT, degC | alarm runs /month (upper bound) | injected recall | injected delay mean, h |
| --- | --- | --- | --- | --- | --- | --- |
| const | spec | 8.039 | 16.897 | 1.93 | 0 % | - |
| const | calibrated | 8.039 | 17.516 | 1.38 | 0 % | - |
| seasonal | spec | 7.933 | 16.237 | 3.86 | 0 % | - |
| seasonal | calibrated | 7.933 | 16.237 | 3.86 | 0 % | - |

### ETTh2 (17420 rows, 2016-07-01 00:00:00+00:00 .. 2018-06-26 19:00:00+00:00)

| theta_a | fit mode | MAE, degC | FIT, degC | alarm runs /month (upper bound) | injected recall | injected delay mean, h |
| --- | --- | --- | --- | --- | --- | --- |
| const | spec | 4.957 | 16.403 | 1.93 | 0 % | - |
| const | calibrated | 4.957 | 16.712 | 1.65 | 0 % | - |
| seasonal | spec | 4.972 | 16.407 | 1.65 | 0 % | - |
| seasonal | calibrated | 4.972 | 16.653 | 1.65 | 0 % | - |
<!-- END ETT -->
