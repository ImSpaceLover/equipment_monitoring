# API

All REST calls go through the api-gateway `http://localhost:8080` with `Authorization: Bearer <JWT>`
(obtained from `POST /api/auth/login`). Each Spring service also serves Swagger UI at `/swagger-ui.html`
(inside the compose network), ml-twin and the emulator at `/docs`. Errors are JSON `{error, message}`
(or `{ts, status, error, message}`). Roles: `LAB`, `OPERATOR`, `ENGINEER`, `ADMIN`, `DEMO` (demonstration of
scenarios, user `demo`); `ADMIN` is allowed everywhere.

## Gateway routes and roles

| Path | Service | Roles at the gateway |
| --- | --- | --- |
| `/api/auth/login`, `/api/auth/refresh` | auth-service | public (refresh needs a valid token) |
| `/api/auth/me` | auth-service | any |
| `/api/auth/**`, `/api/audit/**`, `/api/admin/**` | auth-service | ADMIN |
| `/api/admin/system` | api-gateway itself | ADMIN |
| `/api/collector/**` | collector-service | OPERATOR, ENGINEER |
| `/api/processing/**` | processing-service | OPERATOR, ENGINEER |
| `/api/tests/**` | test-service | LAB, ENGINEER |
| `/api/diagnostics/monitor/**` | diagnostics-service | ENGINEER (engineer monitor; checked before the next row) |
| `/api/diagnostics/**`, `/ws` | diagnostics-service | any (incl. DEMO) |
| `/api/ml/**` (prefix `/api` removed) | ml-twin | ENGINEER |
| `/api/reports/**`, `/api/work-orders/**` | report-service | ENGINEER |
| `/api/emulator/**` (prefix removed) | asutp-emulator | DEMO |

The token may also be passed as `?token=` (used for the WebSocket). Services check roles again
(`@PreAuthorize`); the finer rules are given below.

Role matrix (gateway; ADMIN everywhere):

| Role | auth (`/me`) | collector, processing | tests | diagnostics, `/ws` | ml, reports, work orders | emulator |
| --- | --- | --- | --- | --- | --- | --- |
| LAB | yes | - | yes | read | - | - |
| OPERATOR | yes | yes | - | read, acknowledge | - | - |
| ENGINEER | yes | yes | read | read, acknowledge, rules, monitor | yes | - |
| DEMO | yes | - | - | read | - | yes |

## api-gateway

| Method and path | Roles | Description |
| --- | --- | --- |
| `GET /api/admin/system` | ADMIN | health of every upstream, polled concurrently with a 2 s timeout: `[{service, title, status: "UP"\|"DOWN", responseMs, url, error}]` in the order auth-service, collector-service, test-service, processing-service, diagnostics-service, report-service, ml-twin, asutp-emulator; `url` = polled URL (`/actuator/health`, `/health` for ml-twin and the emulator); `error` = reason of DOWN (`HTTP 503`, `нет ответа за 2000 мс`, connection error), `null` when UP |

## auth-service

| Method and path | Roles | Description |
| --- | --- | --- |
| `POST /api/auth/login` `{login, password}` | public | `{token, tokenType, expiresAt, user:{id, login, fullName, role, roleName, isActive}}`; 401 on wrong credentials |
| `POST /api/auth/refresh` | valid token | new token, same shape |
| `GET /api/auth/me` | any | current user |
| `GET/POST /api/auth/users`, `GET/PUT /api/auth/users/{id}`, `POST /api/auth/users/{id}/password` | ADMIN | users (`{login, fullName, roleCode, password, isActive}`) |
| `GET/POST /api/auth/roles`, `PUT /api/auth/roles/{id}` | ADMIN | roles (only the name may change) |
| `GET /api/audit?from&to&user&action&objectType&page&size` | ADMIN | `{content:[{id, ts, userId, userLogin, userFullName, action, objectType, objectId, details}], page, size, totalElements, totalPages}` |
| `GET /api/admin/sql/tables` | ADMIN | `{database, pgAdminUrl, tables:[{name, description, columns:[{name, type}]}]}` for the allowed tables in schema `monitoring` |
| `POST /api/admin/sql/query` | ADMIN | `{sql}` → `{table, columns, rows, truncated}`. Cells are strings or JSON null. See [SQL syntax and limits](GUI.md#база-данных-sql). |
| `POST /api/admin/backup` | ADMIN | requests a `pg_dump` (`{name, status:"requested"}`) |
| `GET /api/admin/backups`, `GET /api/admin/backups/{name}`, `GET /api/admin/backups/{name}/download` | ADMIN | list / status / file |

## collector-service

| Method and path | Roles | Description |
| --- | --- | --- |
| `GET /api/collector/channels?equipmentId` | OPERATOR, ENGINEER | channels with last value, OPC status, source ts, receive time, age, status `ok`/`late`/`no_data` |
| `GET /api/collector/connections`, `GET /api/collector/sessions?connectionId&limit` | OPERATOR, ENGINEER | OPC UA connections, communication sessions |
| `GET /api/collector/failures?status=open\|resolved\|closed\|all&equipmentId&from&to&limit` | OPERATOR, ENGINEER | IS failures, newest first: `[{id, kind, status, connectionId, connectionName, channelId, equipmentId, parameterCode, parameterName, description, detectedAt, resolvedAt, confirmedBy, confirmedByLogin}]`; `equipmentId` = failures of the unit's channels and connection failures of its connection; `from` (incl.) / `to` (excl.) filter `detectedAt` (wall time, ISO-8601); `limit` 1..2000, default 200 |
| `POST /api/collector/failures/{id}/confirm` | OPERATOR, ENGINEER | "elimination confirmed": status `closed`, `confirmed_by` |
| `GET /api/collector/equipment-types`, `GET/POST /api/collector/equipment-types/{type}/parameters`, `DELETE .../parameters/{code}` | read: OPERATOR, ENGINEER; write: ENGINEER | type parameter templates |
| `GET/POST /api/collector/equipment`, `GET/PUT /api/collector/equipment/{code}` | read: OPERATOR, ENGINEER; write: ENGINEER | equipment |
| `GET /api/collector/equipment/{code}/passport`, `PUT /api/collector/equipment/{code}/passport/{parameterCode}` `{value}` | read: OPERATOR, ENGINEER; write: ENGINEER | current passport values `[{parameterCode, parameterName, unit, kind, valueNum, valueText, validFrom, source}]` (`parameterName` = `parameter.name`, `unit` as stored, e.g. `degC`, `kV`); a change closes the old row (`valid_to`) and adds a new one |
| `GET/POST /api/collector/parameters`, `PUT /api/collector/parameters/{code}` | read: OPERATOR, ENGINEER; write: ENGINEER | parameter catalogue |

## processing-service

| Method and path | Roles | Description |
| --- | --- | --- |
| `GET /api/processing/measurements?equipmentId&parameterCode&channelId&from&to&limit` | OPERATOR, ENGINEER | raw measurements with validity and reason, newest first |
| `GET /api/processing/validity-rules`, `PUT /api/processing/validity-rules/{id}` `{minValue, maxValue, maxRatePerMin, stuckHours}` | read: OPERATOR, ENGINEER; write: ENGINEER | validity rules |
| `GET /api/processing/invalid-reasons`, `/test-conditions`, `/test-norms` | OPERATOR, ENGINEER | reference data |
| `GET /api/processing/events?equipmentId&from&to&limit` | OPERATOR, ENGINEER | ASU TP events, newest first: `[{id, equipmentId, eventType, eventTypeName, ts, value, recordPath}]`; `from`/`to` inclusive, model time; `limit` 1..5000, default 200 |

## diagnostics-service

| Method and path | Roles | Description |
| --- | --- | --- |
| `GET /api/diagnostics/equipment` | any | TSN cards: `thetaO, thetaOSource, thetaH, V, L, remainingLifeH, remainingLifePct, warningLevel, ml{E, fit, level, modelVersion}`. `warningLevel` is the maximum active level (0 if none). Acknowledgement leaves `ml.level` unchanged. |
| `GET /api/diagnostics/thermal/{eq}/history?from&to&hours=24` | any | `{points:[{ts, thetaH, thetaOCalc, V, L, remainingLifeH, remainingLifePct, topOil, ambient, iHv}]}`, default = last hours before the latest data; any range, bucketed to <= ~2000 points (bucket >= 1 min, means) |
| `GET /api/diagnostics/thermal/{eq}/extent` | any | model-time span of the stored data: `{equipmentId, from, to, mlFrom, mlTo}`; `from`/`to` = first/last minute of the thermal calculation, `mlFrom`/`mlTo` = first/last ML hour, `null` when there is none; 404 for an unknown unit |
| `GET /api/diagnostics/ml/{eq}/history?from&to&hours` | any | `{equipmentId, from, to, modelVersion, fit, points:[{ts, predicted, measured, E, level}]}`; any range, bucketed to <= ~2000 points (bucket >= 1 h; mean prediction/measurement, highest `level` of the bucket) |
| `GET /api/diagnostics/thermal/{eq}/explain?ts` | any | full calculation: inputs, constants, previous state, intermediate values, results, formulas, clause of IEC 60076-7 |
| `GET /api/diagnostics/warnings?status=active\|acknowledged\|reset\|open\|all&equipmentId&from&to&limit` | any | warnings, newest first; `from`/`to` filter `raisedAt` (model time, inclusive); `limit` 1..5000, default 500 (complete history of a unit: `status=all&equipmentId=TSN-1&limit=5000`) |
| `POST /api/diagnostics/warnings/{id}/ack?expectedLevel` | ENGINEER, OPERATOR, ADMIN | Returns the updated warning. Optional `expectedLevel` protects against a level change while the operator is reading. A different level or a reset returns 409. Repeating an acknowledgement preserves its first author and time. |
| `GET /api/diagnostics/rules`, `PUT /api/diagnostics/rules/{id}` `{threshold, holdHours, resetHours}` | read: any; write: ENGINEER | warning setpoints |
| `GET /api/diagnostics/methods`, `GET /api/diagnostics/regulations` | any | reference data |

### Engineer monitor read model (`/api/diagnostics/monitor`, ENGINEER and ADMIN)

Read-only API of the engineer monitor (Cobalt). The gateway and the service both allow only ENGINEER and ADMIN
(OPERATOR, LAB, DEMO -> 403, no token -> 401); the original `/api/diagnostics/**` endpoints above are unchanged.
Every request is one read-only REPEATABLE READ transaction with set-based SQL (no query per row or per chart).
All timestamps are UTC ISO-8601 in **model time**; every interval is half-open `[from, to)`.

`modelTo` (the watermark) = latest sampled minute of any non-EVENT channel of the accessible TSN + 1 minute;
`null` when no measurement exists. Minute data is stale when `modelTo - (minute + 60 s) > 120 s`; an ML hour
`[H, H+1h)` is stale when `modelTo - (H + 2 h) > 15 min`.

| Method and path | Description |
| --- | --- |
| `GET /monitor/snapshot?fields=K1,K2` | `{revision, serverTime, modelTo, total, warningsAvailable, eventHour{from,to}, rows:[{equipmentId, name, location, activeCount, acknowledgedCount, maxActiveLevel, lastSampleTs, values:{KEY: cell}}]}`. Every accessible TSN (no paging), natural order of the code. `fields` = keys of the table below (empty = fixed columns only); an unknown key -> 400 `unknown_key`. Counts are aggregated over all open warnings (independent of any list limit); when they cannot be read `warningsAvailable=false` and the counts are `null` (never 0). `maxActiveLevel` is 0 when there is no active warning. |
| `GET /monitor/{eq}/context?limit=100&cursor=` | `{equipmentId, name, location, ratedPower{value, unit, source, effectiveFrom}, modelTo, lastSampleTs, extents:{KEY:{from,to}\|null}, cadenceSeconds:{KEY:60\|3600}, warningsAvailable, activeCount, acknowledgedCount, warnings:[warning], evidence:{warningId: ml evidence}, nextCursor}`. Open warnings (active + acknowledged) ordered level desc, `raisedAt` desc, id; `limit` 1..500 (default 100), opaque keyset `cursor` from `nextCursor` (`null` = last page). `evidence` = the ML result linked to ML warnings: `{hour, modelVersion, measured, predicted, E, fit, level, exceedCount, windowSize, windowContinuous}`. Extents are exclusive (`to` = last minute + 60 s, last ML hour + 3600 s). Unknown TSN -> 404 `unknown_equipment`. |
| `POST /monitor/{eq}/series` | Body `{windows:[{id, compareTo?, keys:[...], from, to, stepSeconds?, maxPoints?}]}` -> `{equipmentId, series:[{windowId, key, unit, source, stat, stepSeconds, from, to, points:[point], reason}], errors:[{windowId, key, code, retryable}]}`. |

Cell (`values.KEY` of the snapshot): `{value, ts, to?, source, sourceKey?, quality, stale, reason?, effectiveFrom?,
modelVersion?, provenance?, derived?, windowSize?, windowContinuous?}`; `value` is always present (`null` =
unknown). `quality` is `valid | partial | restored | invalid | missing | unavailable`; `reason` is one of
`no_measurement, invalid_measurement, stale, not_computed, no_rated_current, no_event_coverage, ml_not_published,
ml_mixed_versions, no_data`. Rules:

- `TOP_OIL`: measured minute mean; when the latest oil minute is not valid (or the thermal estimate is newer) the
  thermal estimate is shown with `source:"thermal", sourceKey:"THETA_O_CALC", reason:"no_measurement"`.
  A latest minute with only restored samples gives the restored mean with `quality:"restored"`.
- `FANS_ON` is a boolean. `K = I_HV / RATED_CURRENT_HV` with the rated current effective at that minute
  (missing or <= 0 -> `null`, `no_rated_current`).
- `EVENT_COUNT` covers `eventHour` (= the last completed model hour before `modelTo`): distinct events, but only
  when the event feed demonstrably worked (collector heartbeat: minutes with at least one sample on the unit's
  EVENT-channel connection). No coverage -> `null`, `missing`, `no_event_coverage`; partial -> the count with
  `partial`.
- ML keys refer to the latest model hour (`ts` .. `to`); `modelVersion` from `ml_evidence`. Hours published
  before `ml_evidence` existed are `provenance:"legacy"`: `E` is derived from the measured hour mean
  (`derived:true`), `ML_EXCEED_HOURS` is `null` (`no_data`, never inferred from the level). No ML -> `missing`,
  `ml_not_published`; several model versions for one hour that cannot be told apart -> `unavailable`,
  `ml_mixed_versions`.
- `RATED_POWER_MVA` (column only, no series): passport value effective at `modelTo`, with `source` and
  `effectiveFrom`; never stale.

Keys (`unit`, `stat`; `unit`/`stat` are also returned in every series): `TOP_OIL`, `AMBIENT` (degC, mean,
asutp), `THETA_H`, `THETA_O_CALC` (degC, mean, thermal), `ML_PREDICTED`, `E` (degC, mean, ml), `I_HV` (A, mean),
`U_LV` (kV, mean), `K` (ratio, mean, derived), `TAP_POS` (position, last), `FANS_ON` (bool, last; 0/1 in series),
`EVENT_COUNT` (events, count), `ML_RESIDUAL_LEVEL` (level, max), `ML_EXCEED_HOURS` (h, last), `V` (ratio, mean),
`L` (min, last), `REMAINING_LIFE` (h, last), `REMAINING_LIFE_PCT` (pct, last), `RATED_POWER_MVA` (MVA, snapshot
only). Minute keys have a 60 s cadence, ML keys 3600 s.

Series rules:

- Steps: 60, 300, 900, 1800, 3600, 7200, 14400, 21600, 43200, 86400 s. Without `stepSeconds` the smallest step
  with `ceil(duration / step) <= maxPoints` (default 240, max 1200). ML keys use whole UTC hours: step >= 3600,
  buckets aligned to the hour of `from`; a bucket reaching outside the window is `edge:true` with `value:null`.
  A window with `compareTo` (an earlier window of the same request with the same duration) gets the referenced
  window's step per key.
- Minute buckets start at `from` (`time_bucket` with origin `from`); every bucket is returned (gaps as
  `value:null`). Point: `{ts, to, value, min?, max?, quality, valid, expected, invalid, restored,
  restoredValue?, changeCount?, reason?}`; counts are minutes, statistics are over minute means of valid samples.
  Only restored data -> `value:null`, `quality:"restored"`, `restoredValue`. Step keys carry `changeCount`.
- ML points add `modelVersion, provenance?, derived?`; a 1-hour point also `fit, measured, predicted, E, level,
  exceedCount, windowSize, windowContinuous`. A coarser bucket spanning two model versions has `value:null`,
  `mixedVersions:true`, `modelVersion:"mixed"`.
- A series without any data has `points:[]` and `reason:"no_coverage"` (`"no_event_coverage"` for EVENT_COUNT).
  A source that fails to read is reported in `errors` (`code:"unavailable", retryable:true`) and the other
  series are still returned.
- Limits: <= 36 windows and <= 36 (window, key) pairs (else 422 `too_many_series`), <= 10 000 buckets in total
  (422 `too_many_points`), window 1 minute .. 31 days, minute aligned, `to <= modelTo`.

Errors: `{code, message, field, correlationId}` (`correlationId` = `X-Correlation-Id` / `X-Request-Id` request
header if it is a plain token, else generated; echoed in the `X-Correlation-Id` response header).

| Status | `code` | When |
| --- | --- | --- |
| 400 | `malformed_request` | body is not JSON of the expected shape, `windows` or a timestamp missing / unparsable |
| 400 | `invalid_request` | empty `windows`, missing / duplicate / too long `id`, empty or duplicate `keys`, `limit` outside 1..500 |
| 400 | `unknown_key` | key not in the table above (`field` = `fields` or `windows[i].keys`) |
| 400 | `invalid_cursor` | `cursor` is not a value returned by `nextCursor` |
| 403 | `forbidden` | role other than ENGINEER / ADMIN |
| 404 | `unknown_equipment` | TSN is not accessible |
| 422 | `invalid_window` | not minute aligned, `from >= to`, duration outside 1 min..31 days, `to` after `modelTo` (or no data at all), bad `compareTo` |
| 422 | `invalid_resolution` | `stepSeconds` not supported, `maxPoints` outside 1..1200 |
| 422 | `too_many_points` | explicit step gives more than `maxPoints`, no step fits, or > 10 000 buckets |
| 422 | `too_many_series` | > 36 windows or > 36 (window, key) pairs |
| 503 | `data_unavailable` | database not reachable (retry) |
| 500 | `internal_error` | unexpected error |

WebSocket: STOMP over WebSocket `ws://localhost:8080/ws?token=<JWT>` (no SockJS).

| Topic | Payload |
| --- | --- |
| `/topic/telemetry/{equipmentId}` | `{"type":"telemetry", ...telemetry.valid}`, `{"type":"thermal", ...thermal.calc}`, `{"type":"ml", ...ml.residual}` |
| `/topic/warnings` | warning (same shape as `GET /warnings`) |
| `/topic/health` | `system.health` message |
| `/topic/notifications` | `notifications` message |

## ml-twin

| Method and path | Roles | Description |
| --- | --- | --- |
| `POST /api/ml/train` `{tsn?, source: synthetic\|measurements, from, to, days, seed, fitMode?: spec\|calibrated}` | ENGINEER | background training, 202 `{jobId}`; measurements need >= 30 days; `fitMode` = threshold mode of the trained model (default: the server's `ML_FIT_MODE`, i.e. `spec`), anything else -> 422 |
| `GET /api/ml/train/{jobId}` | ENGINEER | job status and metrics |
| `GET /api/ml/model` | ENGINEER | active models per TSN; adds `fitMode` (`spec`/`calibrated`), `fitSpec` (the spec-formula threshold, stored for calibrated models too), `fitCalibrated` and `detectionByMode` (`{spec, calibrated}` each with `recall`, `delay_mean_h`, `false_alarms_per_month`); per item also `loadAction` (`loaded`/`trained`), `loadReason` (fixed code, see below) and `loadedAt` — how the active model came to be at start-up |
| `GET /api/ml/report`, `GET /api/ml/report/img/{name}` | ENGINEER | quality report (markdown, metrics, PNG plots) |
| `GET /health` | none | `{"status": "UP"\|"STARTING", "models": {tsn: version}, "modelStatus": {tsn: {action, reason, version, at}}, "kafka", "residualsPublished"}`; 200 once every TSN has an active model, else 503. `modelStatus[tsn].reason` is one of `active_model_loaded`, `no_active_model`, `file_missing`, `file_unreadable`, `feature_set_changed`, `no_database_latest_file`, `manual_retrain` |

## test-service

| Method and path | Roles | Description |
| --- | --- | --- |
| `GET /api/tests/schedule?equipmentCode&status` | LAB, ENGINEER | test schedule with `daysLeft`, status `planned/due/overdue/done` |
| `GET /api/tests/test-types`, `/instruments`, `/equipment` | LAB, ENGINEER | reference data (results/conditions with norms and admissible ranges) |
| `POST /api/tests/protocols` | LAB | `{equipmentTestTypeId, testDate, instrumentId, results:[{parameterCode, value}], conditions:[...], sample?}` -> protocol `draft` |
| `GET /api/tests/protocols?status&equipmentCode`, `GET /api/tests/protocols/{id}` | LAB, ENGINEER | protocols, newest first (`equipmentCode` = one unit's history); detail has results, conditions, `remarks`, `notes`, revisions |
| `POST /api/tests/protocols/{id}/revise` | LAB | new revision (revision + 1, `previous_id`) |
| `POST /api/tests/protocols/{id}/approve` | LAB | `approved`, updates `last_date/next_date`; 409 while the check is pending or with remarks |
| `GET /api/tests/protocols/{id}/pdf` | LAB, ENGINEER | printable protocol (equipment as ТСН-n, units and statuses in Russian) |
| `POST /internal/protocols/{id}/validation` | internal | result of the check from processing-service |
| `POST /internal/schedule/{id}/next-date` | internal | `extra_test` work order from report-service |

## report-service

| Method and path | Roles | Description |
| --- | --- | --- |
| `POST /api/reports` `{periodFrom?, periodTo?, equipment?, lastModelDay?}` | ENGINEER | draft report (summary per TSN, warnings, failures, protocols, events, overdue tests, recommendations) |
| `GET /api/reports`, `GET /api/reports/{id}` | ENGINEER | list / content |
| `GET /api/reports/{id}/pdf`, `GET /api/reports/{id}/docx` | ENGINEER | documents (equipment as ТСН-n, statuses and parameters in Russian) |
| `POST /api/reports/{id}/approve` | ENGINEER | `approved` |
| `POST /api/reports/{id}/work-orders` `{equipmentCode, kind: maintenance\|extra_test, equipmentTestTypeId\|testTypeCode, text, dueDate}` | ENGINEER | work order; `extra_test` moves `next_date` |
| `GET /api/work-orders?status&equipmentCode` (one unit's history), `GET /api/reports/{id}/work-orders`, `PUT/PATCH /api/work-orders/{id}` `{status}` | ENGINEER | work orders (`issued/in_progress/done/cancelled`) |

## asutp-emulator (`http://localhost:8090`, or `/api/emulator/**` via the gateway: DEMO, ADMIN)

| Method and path | Description |
| --- | --- |
| `GET /health`, `GET /state` | model clock, current values per TSN, active scenarios |
| `GET /scenarios` | scenarios with their state per TSN |
| `POST /scenarios/{name}/start?tsn=TSN-1`, `POST /scenarios/{name}/stop?tsn=TSN-1` | `overload`, `fan_failure`, `sensor_freeze`, `spike`, `comm_loss`, `short_circuit`; no `tsn` = both |

## Kafka topics

See `docs/DESIGN.md` §7 and spec section 8. Messages are JSON, key = equipment code.

`ml.residual` `{ts, equipmentId, modelVersion, predicted, measured, E, fit, level, exceedCount?, windowSize?,
windowContinuous?}`: `ts` = start of the model hour. The last three fields are optional (older producers omit
them; consumers ignore unknown fields): `exceedCount` = observations of the level window with `|E| > fit` (the
count behind `level`), `windowSize` = observations in the window (<= 6), `windowContinuous` = the window is six
consecutive model hours. diagnostics-service stores each result in `ml_evidence` (key unit, hour, model
version; a replay changes nothing) together with `calc_value` in one transaction.
