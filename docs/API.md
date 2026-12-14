# API

All REST calls go through the api-gateway `http://localhost:8080` with `Authorization: Bearer <JWT>`
(obtained from `POST /api/auth/login`). Each Spring service also serves Swagger UI at `/swagger-ui.html`
(inside the compose network), ml-twin and the emulator at `/docs`. Errors are JSON `{error, message}`
(or `{ts, status, error, message}`). Roles: `LAB`, `OPERATOR`, `ENGINEER`, `ADMIN`; `ADMIN` is allowed everywhere.

## Gateway routes and roles

| Path | Service | Roles at the gateway |
| --- | --- | --- |
| `/api/auth/login`, `/api/auth/refresh` | auth-service | public (refresh needs a valid token) |
| `/api/auth/me` | auth-service | any |
| `/api/auth/**`, `/api/audit/**`, `/api/admin/**` | auth-service | ADMIN |
| `/api/collector/**` | collector-service | OPERATOR, ENGINEER |
| `/api/processing/**` | processing-service | OPERATOR, ENGINEER |
| `/api/tests/**` | test-service | LAB, ENGINEER |
| `/api/diagnostics/**`, `/ws` | diagnostics-service | any |
| `/api/ml/**` (prefix `/api` removed) | ml-twin | ENGINEER |
| `/api/reports/**`, `/api/work-orders/**` | report-service | ENGINEER |
| `/api/emulator/**` (prefix removed) | asutp-emulator | ENGINEER |

The token may also be passed as `?token=` (used for the WebSocket). Services check roles again
(`@PreAuthorize`); the finer rules are given below.

## auth-service

| Method and path | Roles | Description |
| --- | --- | --- |
| `POST /api/auth/login` `{login, password}` | public | `{token, tokenType, expiresAt, user:{id, login, fullName, role, roleName, isActive}}`; 401 on wrong credentials |
| `POST /api/auth/refresh` | valid token | new token, same shape |
| `GET /api/auth/me` | any | current user |
| `GET/POST /api/auth/users`, `GET/PUT /api/auth/users/{id}`, `POST /api/auth/users/{id}/password` | ADMIN | users (`{login, fullName, roleCode, password, isActive}`) |
| `GET/POST /api/auth/roles`, `PUT /api/auth/roles/{id}` | ADMIN | roles (only the name may change) |
| `GET /api/audit?from&to&user&action&objectType&page&size` | ADMIN | `{content:[{id, ts, userId, userLogin, userFullName, action, objectType, objectId, details}], page, size, totalElements, totalPages}` |
| `POST /api/admin/backup` | ADMIN | requests a `pg_dump` (`{name, status:"requested"}`) |
| `GET /api/admin/backups`, `GET /api/admin/backups/{name}`, `GET /api/admin/backups/{name}/download` | ADMIN | list / status / file |

## collector-service

| Method and path | Roles | Description |
| --- | --- | --- |
| `GET /api/collector/channels?equipmentId` | OPERATOR, ENGINEER | channels with last value, OPC status, source ts, receive time, age, status `ok`/`late`/`no_data` |
| `GET /api/collector/connections`, `GET /api/collector/sessions?connectionId&limit` | OPERATOR, ENGINEER | OPC UA connections, communication sessions |
| `GET /api/collector/failures?status=open\|resolved\|closed\|all` | OPERATOR, ENGINEER | IS failures |
| `POST /api/collector/failures/{id}/confirm` | OPERATOR, ENGINEER | "elimination confirmed": status `closed`, `confirmed_by` |
| `GET /api/collector/equipment-types`, `GET/POST /api/collector/equipment-types/{type}/parameters`, `DELETE .../parameters/{code}` | read: OPERATOR, ENGINEER; write: ENGINEER | type parameter templates |
| `GET/POST /api/collector/equipment`, `GET/PUT /api/collector/equipment/{code}` | read: OPERATOR, ENGINEER; write: ENGINEER | equipment |
| `GET /api/collector/equipment/{code}/passport`, `PUT /api/collector/equipment/{code}/passport/{parameterCode}` `{value}` | read: OPERATOR, ENGINEER; write: ENGINEER | passport values with history (`valid_from/valid_to`) |
| `GET/POST /api/collector/parameters`, `PUT /api/collector/parameters/{code}` | read: OPERATOR, ENGINEER; write: ENGINEER | parameter catalogue |

## processing-service

| Method and path | Roles | Description |
| --- | --- | --- |
| `GET /api/processing/measurements?equipmentId&parameterCode&channelId&from&to&limit` | OPERATOR, ENGINEER | raw measurements with validity and reason, newest first |
| `GET /api/processing/validity-rules`, `PUT /api/processing/validity-rules/{id}` `{minValue, maxValue, maxRatePerMin, stuckHours}` | read: OPERATOR, ENGINEER; write: ENGINEER | validity rules |
| `GET /api/processing/invalid-reasons`, `/events`, `/test-conditions`, `/test-norms` | OPERATOR, ENGINEER | reference data, ASU TP events |

## diagnostics-service

| Method and path | Roles | Description |
| --- | --- | --- |
| `GET /api/diagnostics/equipment` | any | TSN cards: `thetaO, thetaOSource, thetaH, V, L, remainingLifeH, remainingLifePct, warningLevel, ml{E, fit, level, modelVersion}` |
| `GET /api/diagnostics/thermal/{eq}/history?from&to&hours=24` | any | `{points:[{ts, thetaH, thetaOCalc, V, L, remainingLifeH, remainingLifePct, topOil, ambient, iHv}]}`, default = last hours before the latest data |
| `GET /api/diagnostics/ml/{eq}/history?from&to&hours` | any | `{points:[{ts, predicted, measured, E, level}], fit, modelVersion}` |
| `GET /api/diagnostics/thermal/{eq}/explain?ts` | any | full calculation: inputs, constants, previous state, intermediate values, results, formulas, clause of IEC 60076-7 |
| `GET /api/diagnostics/warnings?status=active\|acknowledged\|reset\|open\|all&equipmentId&from&to` | any | warnings |
| `POST /api/diagnostics/warnings/{id}/ack` | ENGINEER, OPERATOR | acknowledge |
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
| `POST /api/ml/train` `{tsn?, source: synthetic\|measurements, from, to, days, seed}` | ENGINEER | background training, 202 `{jobId}`; measurements need >= 30 days |
| `GET /api/ml/train/{jobId}` | ENGINEER | job status and metrics |
| `GET /api/ml/model` | ENGINEER | active models per TSN |
| `GET /api/ml/report`, `GET /api/ml/report/img/{name}` | ENGINEER | quality report (markdown, metrics, PNG plots) |

## test-service

| Method and path | Roles | Description |
| --- | --- | --- |
| `GET /api/tests/schedule?equipmentCode&status` | LAB, ENGINEER | test schedule with `daysLeft`, status `planned/due/overdue/done` |
| `GET /api/tests/test-types`, `/instruments`, `/equipment` | LAB, ENGINEER | reference data (results/conditions with norms and admissible ranges) |
| `POST /api/tests/protocols` | LAB | `{equipmentTestTypeId, testDate, instrumentId, results:[{parameterCode, value}], conditions:[...], sample?}` -> protocol `draft` |
| `GET /api/tests/protocols?status&equipmentCode`, `GET /api/tests/protocols/{id}` | LAB, ENGINEER | protocols; detail has results, conditions, `remarks`, `notes`, revisions |
| `POST /api/tests/protocols/{id}/revise` | LAB | new revision (revision + 1, `previous_id`) |
| `POST /api/tests/protocols/{id}/approve` | LAB | `approved`, updates `last_date/next_date`; 409 while the check is pending or with remarks |
| `GET /api/tests/protocols/{id}/pdf` | LAB, ENGINEER | printable protocol |
| `POST /internal/protocols/{id}/validation` | internal | result of the check from processing-service |
| `POST /internal/schedule/{id}/next-date` | internal | `extra_test` work order from report-service |

## report-service

| Method and path | Roles | Description |
| --- | --- | --- |
| `POST /api/reports` `{periodFrom?, periodTo?, equipment?, lastModelDay?}` | ENGINEER | draft report (summary per TSN, warnings, failures, protocols, events, overdue tests, recommendations) |
| `GET /api/reports`, `GET /api/reports/{id}` | ENGINEER | list / content |
| `GET /api/reports/{id}/pdf`, `GET /api/reports/{id}/docx` | ENGINEER | documents |
| `POST /api/reports/{id}/approve` | ENGINEER | `approved` |
| `POST /api/reports/{id}/work-orders` `{equipmentCode, kind: maintenance\|extra_test, equipmentTestTypeId\|testTypeCode, text, dueDate}` | ENGINEER | work order; `extra_test` moves `next_date` |
| `GET /api/work-orders?status&equipmentCode`, `GET /api/reports/{id}/work-orders`, `PUT/PATCH /api/work-orders/{id}` `{status}` | ENGINEER | work orders (`issued/in_progress/done/cancelled`) |

## asutp-emulator (`http://localhost:8090`, or `/api/emulator/**` via the gateway)

| Method and path | Description |
| --- | --- |
| `GET /health`, `GET /state` | model clock, current values per TSN, active scenarios |
| `GET /scenarios` | scenarios with their state per TSN |
| `POST /scenarios/{name}/start?tsn=TSN-1`, `POST /scenarios/{name}/stop?tsn=TSN-1` | `overload`, `fan_failure`, `sensor_freeze`, `spike`, `comm_loss`, `short_circuit`; no `tsn` = both |

## Kafka topics

See `docs/DESIGN.md` §7 and spec section 8. Messages are JSON, key = equipment code.
