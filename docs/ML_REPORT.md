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
* models: `Ridge` and `LightGBM` (fallback `HistGradientBoosting`), both physics-informed hybrids
  (`mltwin/predict.py`): a prior of `theta_o` computed from the same 15 features only - the first-order IEC 60076-7
  top-oil equation driven by `theta_a + steady_rise(K)` of the current and the 3 lagged hours, ONAF/ONAN constants
  blended by `fans_on_share` - plus the regressor on the residual `theta_o - prior` (prior also given as an input);
  selection by validation MAE. A pure tree model (tried first) reached test MAE 0.18 degC but only 41 % recall,
  because it cannot extrapolate to "fans reported on" in the cold season and saturates at overload K = 1.3;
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
* the false-alarm target is **not met** when overload episodes are counted: after a 3 h overload (K = 1.3) the oil
  cools down for several hours, but the fixed feature set has only 3 hourly lags of `K_mean`/`theta_a`, so the
  model cannot know that an overload happened 4-6 h ago; almost every overload episode produces one ML warning
  episode in its tail. Outside the overload episodes and their 12 h tail the rate is within the target (see the
  informative row). The anomaly set has ~1.3-1.8 overloads per month, far more than real operation;
* the remaining false alarms cluster in evenings of September (top oil just below the 60 degC fan threshold,
  fan state of previous hours is not a feature);
* with the time split the test period is November-December (no fans), while validation (FIT) is
  September-November; the test MAE is therefore lower than the validation MAE.

<!-- BEGIN TSN-1 -->
## TSN-1

* model version: `v20261214044343` (LightGBM hybrid), file `/home/user/equipment_monitoring/ml-twin/models/TSN-1/v20261214044343.joblib`
* trained: 2026-12-14 04:43:43 UTC; data: synthetic, 365 days from 2025-01-01T00:00:00+00:00, seed 42
* periods: train 2025-01-01T03:00:00+00:00 .. 2025-09-13T12:00:00+00:00 (6130 h), validation 2025-09-13T13:00:00+00:00 .. 2025-11-07T05:00:00+00:00 (1313 h), test 2025-11-07T06:00:00+00:00 .. 2025-12-31T23:00:00+00:00 (1314 h)
* FIT = 0.785 degC, sigma = std(E) = 0.196 degC (validation); level thresholds (hours of |E| > FIT among the last 6): L1 >= 1, L2 >= 2, L3 >= 4, L4 >= 6, L4 also if |E| > 2 FIT

### Forecast accuracy (theta_o, degC)

| Model | Val MAE | Test MAE | Test RMSE | Test R2 |
| --- | --- | --- | --- | --- |
| Ridge hybrid | 0.506 | 0.327 | 0.432 | 0.9983 |
| LightGBM hybrid (selected) | 0.102 | 0.056 | 0.072 | 1.0000 |
| IEC 60076-7 difference equations (ONAF constants) | - | 4.141 | 4.294 | 0.8286 |

### Detection (labelled anomaly set)

| Metric | Value | Target | Status |
| --- | --- | --- | --- |
| Test MAE, degC | 0.056 | <= 1.5 | met |
| Recall of fan_failure episodes | 46/46 = 100.0 % | >= 90 % | met |
| False alarms per month | 2.32 (23 in 7142 h, of them 15 during/after overload) | <= 1 | **NOT MET** |
| False alarms per month outside overload episodes and their 12 h tail (informative) | 0.83 (8) | - | - |
| Detection delay, h (mean / median / max) | 1.0 / 1.0 / 1 | - | - |
| Overload episodes (label 0) | 15 | - | - |

False alarm starts: 2025-01-09T05:00:00+00:00, 2025-02-16T05:00:00+00:00, 2025-03-04T15:00:00+00:00, 2025-03-11T19:00:00+00:00, 2025-03-31T17:00:00+00:00, 2025-04-16T14:00:00+00:00, 2025-05-10T17:00:00+00:00, 2025-05-11T15:00:00+00:00, 2025-05-12T15:00:00+00:00, 2025-05-27T06:00:00+00:00, 2025-07-09T05:00:00+00:00, 2025-07-26T22:00:00+00:00, 2025-08-04T05:00:00+00:00, 2025-08-27T17:00:00+00:00, 2025-09-16T21:00:00+00:00, 2025-09-17T21:00:00+00:00, 2025-09-18T19:00:00+00:00, 2025-09-19T15:00:00+00:00, 2025-09-21T17:00:00+00:00, 2025-11-15T00:00:00+00:00, 2025-11-29T15:00:00+00:00, 2025-12-14T11:00:00+00:00, 2025-12-21T10:00:00+00:00

![forecast TSN-1](img/ml_TSN-1_forecast.png)

![residual TSN-1](img/ml_TSN-1_residual.png)
<!-- END TSN-1 -->

<!-- BEGIN TSN-2 -->
## TSN-2

* model version: `v20261214044405` (LightGBM hybrid), file `/home/user/equipment_monitoring/ml-twin/models/TSN-2/v20261214044405.joblib`
* trained: 2026-12-14 04:44:06 UTC; data: synthetic, 365 days from 2025-01-01T00:00:00+00:00, seed 42
* periods: train 2025-01-01T03:00:00+00:00 .. 2025-09-13T12:00:00+00:00 (6130 h), validation 2025-09-13T13:00:00+00:00 .. 2025-11-07T05:00:00+00:00 (1313 h), test 2025-11-07T06:00:00+00:00 .. 2025-12-31T23:00:00+00:00 (1314 h)
* FIT = 0.817 degC, sigma = std(E) = 0.204 degC (validation); level thresholds (hours of |E| > FIT among the last 6): L1 >= 1, L2 >= 2, L3 >= 4, L4 >= 6, L4 also if |E| > 2 FIT

### Forecast accuracy (theta_o, degC)

| Model | Val MAE | Test MAE | Test RMSE | Test R2 |
| --- | --- | --- | --- | --- |
| Ridge hybrid | 0.504 | 0.325 | 0.431 | 0.9983 |
| LightGBM hybrid (selected) | 0.097 | 0.054 | 0.069 | 1.0000 |
| IEC 60076-7 difference equations (ONAF constants) | - | 4.141 | 4.294 | 0.8289 |

### Detection (labelled anomaly set)

| Metric | Value | Target | Status |
| --- | --- | --- | --- |
| Test MAE, degC | 0.054 | <= 1.5 | met |
| Recall of fan_failure episodes | 42/42 = 100.0 % | >= 90 % | met |
| False alarms per month | 2.83 (28 in 7114 h, of them 22 during/after overload) | <= 1 | **NOT MET** |
| False alarms per month outside overload episodes and their 12 h tail (informative) | 0.64 (6) | - | - |
| Detection delay, h (mean / median / max) | 1.0 / 1.0 / 1 | - | - |
| Overload episodes (label 0) | 22 | - | - |

False alarm starts: 2025-01-20T14:00:00+00:00, 2025-01-30T15:00:00+00:00, 2025-02-05T16:00:00+00:00, 2025-03-10T17:00:00+00:00, 2025-03-22T08:00:00+00:00, 2025-03-31T16:00:00+00:00, 2025-04-12T14:00:00+00:00, 2025-04-26T16:00:00+00:00, 2025-05-07T03:00:00+00:00, 2025-05-12T15:00:00+00:00, 2025-05-13T20:00:00+00:00, 2025-05-15T02:00:00+00:00, 2025-05-25T05:00:00+00:00, 2025-06-01T06:00:00+00:00, 2025-07-20T01:00:00+00:00, 2025-08-31T22:00:00+00:00, 2025-09-18T15:00:00+00:00, 2025-09-19T15:00:00+00:00, 2025-09-20T15:00:00+00:00, 2025-09-21T17:00:00+00:00, 2025-09-22T17:00:00+00:00, 2025-09-26T00:00:00+00:00, 2025-09-28T17:00:00+00:00, 2025-10-14T02:00:00+00:00, 2025-10-17T00:00:00+00:00, 2025-10-22T09:00:00+00:00, 2025-11-17T19:00:00+00:00, 2025-12-23T18:00:00+00:00

![forecast TSN-2](img/ml_TSN-2_forecast.png)

![residual TSN-2](img/ml_TSN-2_residual.png)
<!-- END TSN-2 -->
