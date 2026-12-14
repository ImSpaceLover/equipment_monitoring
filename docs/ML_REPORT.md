# ML twin report (ml-twin)

Generated automatically by `mltwin.train` (spec 7.2). Each TSN section is rewritten when its model is retrained
(`POST /ml/train` or `python -m mltwin.train --tsn TSN-1 --synthetic`).

Method in short:
* target `theta_o` = hourly mean of the measured top-oil temperature; features (`mltwin/features.py`, the same function
  in training and streaming): `K_mean, K_max, theta_a, tap_pos, fans_on_share, hour_sin, hour_cos, doy_sin, doy_cos,
  K_mean_lag1..3, theta_a_lag1..3`;
* synthetic data: plant physics of the emulator (`mltwin/thermal.py` = `asutp-emulator/emulator/thermal.py`),
  minute simulation from 2025-01-01T00:00Z, noise N(0, 0.3) degC on TopOil, 0.5 % missing minute values filled by
  linear interpolation, hourly aggregation;
* models: `Ridge` and `LightGBM` (fallback `HistGradientBoosting`), both physics-informed hybrids: an IEC 60076-7
  steady-state/first-order prior of `theta_o` computed from the same features (ONAF/ONAN constants blended by
  `fans_on_share`) plus the regressor on the residual; selection by validation MAE;
* time split 70 / 15 / 15 % without shuffling; `FIT = mean(|E|) + 4 std(|E|)` and `sigma = std(E)` on validation;
* IEC 60076-7 comparison: the pure difference equations (ONAF passport constants, as diagnostics-service computes
  `THETA_O_CALC`) on the same minute inputs, averaged per hour;
* detection: labelled anomaly set (separate simulation) with `fan_failure` episodes (6-48 h, anomaly = 1) and
  `overload` episodes (K = 1.3 for 3 h, anomaly = 0). Level by spec 6.2 with the `ML_EXCEED_HOURS` rules.
  Recall = share of fan_failure episodes where the level reached >= 1 inside the episode; delay = hours from the
  episode start to the end of the first hour with level >= 1; false alarms = episodes of level >= 1 that start
  outside fan_failure episodes and their 12 h recovery tail (overload hours included), per 30 days of such hours.
* targets: recall >= 90 %, <= 1 false alarm per month, MAE <= 1.5 degC (not met values are marked **NOT MET**).

<!-- BEGIN TSN-1 -->
## TSN-1

* model version: `v20261214043439` (LightGBM hybrid), file `models/TSN-1/v20261214043439.joblib`
* trained: 2026-12-14 04:34:40 UTC; data: synthetic, 365 days from 2025-01-01T00:00:00+00:00, seed 42
* periods: train 2025-01-01T03:00:00+00:00 .. 2025-09-13T12:00:00+00:00 (6130 h), validation 2025-09-13T13:00:00+00:00 .. 2025-11-07T05:00:00+00:00 (1313 h), test 2025-11-07T06:00:00+00:00 .. 2025-12-31T23:00:00+00:00 (1314 h)
* FIT = 1.072 degC, sigma = std(E) = 0.252 degC (validation); level thresholds (hours of |E| > FIT among the last 6): L1 >= 1, L2 >= 2, L3 >= 4, L4 >= 6, L4 also if |E| > 2 FIT

### Forecast accuracy (theta_o, degC)

| Model | Val MAE | Test MAE | Test RMSE | Test R2 |
| --- | --- | --- | --- | --- |
| Ridge hybrid | 0.502 | 0.400 | 0.520 | 0.9975 |
| LightGBM hybrid (selected) | 0.147 | 0.055 | 0.072 | 1.0000 |
| IEC 60076-7 difference equations (ONAF constants) | - | 4.141 | 4.294 | 0.8286 |

### Detection (labelled anomaly set)

| Metric | Value | Target | Status |
| --- | --- | --- | --- |
| Test MAE, degC | 0.055 | <= 1.5 | met |
| Recall of fan_failure episodes | 46/46 = 100.0 % | >= 90 % | met |
| False alarms per month | 2.42 (24 in 7142 h, of them 15 during/after overload) | <= 1 | **NOT MET** |
| False alarms per month outside overload episodes and their 12 h tail (informative) | 0.94 (9) | - | - |
| Detection delay, h (mean / median / max) | 2.5 / 1.0 / 8 | - | - |
| Overload episodes (label 0) | 15 | - | - |

False alarm starts: 2025-01-09T06:00:00+00:00, 2025-02-16T06:00:00+00:00, 2025-03-04T16:00:00+00:00, 2025-03-11T19:00:00+00:00, 2025-03-31T17:00:00+00:00, 2025-04-16T15:00:00+00:00, 2025-05-10T19:00:00+00:00, 2025-05-27T07:00:00+00:00, 2025-07-09T03:00:00+00:00, 2025-07-27T01:00:00+00:00, 2025-08-04T03:00:00+00:00, 2025-08-27T18:00:00+00:00, 2025-09-19T15:00:00+00:00, 2025-09-21T18:00:00+00:00, 2025-09-22T18:00:00+00:00, 2025-09-23T18:00:00+00:00, 2025-09-24T19:00:00+00:00, 2025-09-25T19:00:00+00:00, 2025-09-28T19:00:00+00:00, 2025-09-29T19:00:00+00:00, 2025-11-15T00:00:00+00:00, 2025-11-29T16:00:00+00:00, 2025-12-14T12:00:00+00:00, 2025-12-21T11:00:00+00:00

![forecast TSN-1](img/ml_TSN-1_forecast.png)

![residual TSN-1](img/ml_TSN-1_residual.png)
<!-- END TSN-1 -->

<!-- BEGIN TSN-2 -->
## TSN-2

* model version: `v20261214043451` (LightGBM hybrid), file `models/TSN-2/v20261214043451.joblib`
* trained: 2026-12-14 04:34:52 UTC; data: synthetic, 365 days from 2025-01-01T00:00:00+00:00, seed 42
* periods: train 2025-01-01T03:00:00+00:00 .. 2025-09-13T12:00:00+00:00 (6130 h), validation 2025-09-13T13:00:00+00:00 .. 2025-11-07T05:00:00+00:00 (1313 h), test 2025-11-07T06:00:00+00:00 .. 2025-12-31T23:00:00+00:00 (1314 h)
* FIT = 1.071 degC, sigma = std(E) = 0.253 degC (validation); level thresholds (hours of |E| > FIT among the last 6): L1 >= 1, L2 >= 2, L3 >= 4, L4 >= 6, L4 also if |E| > 2 FIT

### Forecast accuracy (theta_o, degC)

| Model | Val MAE | Test MAE | Test RMSE | Test R2 |
| --- | --- | --- | --- | --- |
| Ridge hybrid | 0.499 | 0.395 | 0.518 | 0.9975 |
| LightGBM hybrid (selected) | 0.150 | 0.055 | 0.071 | 1.0000 |
| IEC 60076-7 difference equations (ONAF constants) | - | 4.141 | 4.294 | 0.8289 |

### Detection (labelled anomaly set)

| Metric | Value | Target | Status |
| --- | --- | --- | --- |
| Test MAE, degC | 0.055 | <= 1.5 | met |
| Recall of fan_failure episodes | 42/42 = 100.0 % | >= 90 % | met |
| False alarms per month | 3.34 (33 in 7114 h, of them 21 during/after overload) | <= 1 | **NOT MET** |
| False alarms per month outside overload episodes and their 12 h tail (informative) | 1.27 (12) | - | - |
| Detection delay, h (mean / median / max) | 1.8 / 1.0 / 8 | - | - |
| Overload episodes (label 0) | 22 | - | - |

False alarm starts: 2025-01-20T15:00:00+00:00, 2025-01-30T16:00:00+00:00, 2025-02-05T16:00:00+00:00, 2025-03-10T17:00:00+00:00, 2025-03-22T09:00:00+00:00, 2025-03-31T17:00:00+00:00, 2025-04-12T15:00:00+00:00, 2025-04-26T16:00:00+00:00, 2025-05-07T04:00:00+00:00, 2025-05-15T00:00:00+00:00, 2025-05-25T06:00:00+00:00, 2025-06-01T07:00:00+00:00, 2025-07-19T23:00:00+00:00, 2025-08-31T23:00:00+00:00, 2025-09-18T15:00:00+00:00, 2025-09-19T15:00:00+00:00, 2025-09-21T18:00:00+00:00, 2025-09-22T17:00:00+00:00, 2025-09-23T18:00:00+00:00, 2025-09-24T18:00:00+00:00, 2025-09-25T19:00:00+00:00, 2025-09-26T18:00:00+00:00, 2025-09-27T19:00:00+00:00, 2025-09-28T17:00:00+00:00, 2025-09-29T19:00:00+00:00, 2025-09-30T19:00:00+00:00, 2025-10-01T19:00:00+00:00, 2025-10-03T19:00:00+00:00, 2025-10-14T01:00:00+00:00, 2025-10-16T22:00:00+00:00 ...

![forecast TSN-2](img/ml_TSN-2_forecast.png)

![residual TSN-2](img/ml_TSN-2_residual.png)
<!-- END TSN-2 -->
