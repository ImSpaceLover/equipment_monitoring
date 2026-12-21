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
| ENGINEER | yes | yes | read | read, acknowledge, rules | yes | - |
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
