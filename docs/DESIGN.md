# Design notes (implementation contract)

This file fixes the cross-service contracts that are not spelled out in the spec
(`docs/spec/SPEC.md`). Every service follows it. Decisions and their reasons are listed in
`docs/DECISIONS.md`.

## 1. Repository layout

The repository root is the `monitoring/` directory of spec section 4.

```
pom.xml                 parent (Spring Boot 4.2.0, Spring Cloud 2026.0.0, Java 21)
common/                 Kafka DTO records, topic names, codes, JWT + servlet security, AuditPublisher, ThermalModel (Java)
<x>-service/            Spring services, package ru.electroshop.monitoring.<x> (collector, test, processing,
                        diagnostics, report, auth); api-gateway -> ru.electroshop.monitoring.gateway
asutp-emulator/         Python: emulator/ (server.py, model.py, scenarios.py, api.py, thermal.py), scenarios/*.yaml
ml-twin/                Python: mltwin/ (api.py, consumer.py, features.py, train.py, predict.py, synth.py, thermal.py)
frontend/               React + TS + Vite + antd + echarts + @stomp/stompjs, served by nginx
db/migration/           V1__schema.sql, V2__timescale.sql (both unchanged), V3__seed.sql, V4__demo_role.sql
db/callbacks/           Flyway callback: creates TimescaleDB in schema monitoring before V2
db/init/                Postgres init script (drops the image's pre-installed TimescaleDB from public)
deploy/                 docker-compose.yml, .env.example, docker-compose.proxy.yml, certs/
docs/                   DECISIONS.md, API.md, ML_REPORT.md, DESIGN.md
scripts/acceptance.sh   end-to-end acceptance against the running compose stack
```

Spring service layers: `controller` (REST and `@KafkaListener`), `service`, `repository`
(Spring Data JPA, and Kafka producers via `KafkaTemplate`), `entity`, `dto`, `config`.

## 2. Ports and hostnames (compose network)

| Service | Host | Port |
| --- | --- | --- |
| api-gateway | api-gateway | 8080 (published) |
| collector-service | collector-service | 8081 |
| test-service | test-service | 8082 |
| processing-service | processing-service | 8083 |
| diagnostics-service | diagnostics-service | 8084 |
| ml-twin | ml-twin | 8085 |
| report-service | report-service | 8086 |
| auth-service | auth-service | 8087 |
| asutp-emulator | asutp-emulator | 4840 OPC UA, 8090 REST (published) |
| frontend (nginx) | frontend | 80 in container, published as 3000 |
| postgres | postgres | 5432 |
| kafka | kafka | 9092 |
| pgAdmin | pgadmin | 5050 published; Kafka UI 8089 published |

## 3. Environment variables (all services)

| Variable | Default (compose) | Used by |
| --- | --- | --- |
| `DB_HOST`, `DB_PORT`, `DB_NAME` | postgres, 5432, monitoring | all with DB |
| `DB_USER`, `DB_PASSWORD` | monitoring / monitoring | all with DB |
| `KAFKA_BOOTSTRAP_SERVERS` | kafka:9092 | all |
| `JWT_SECRET` | demo value in compose | auth, gateway, all Spring services, ml-twin |
| `DEMO_MODE` | true | emulator (TIME_SCALE=60), ml-twin, test-service (schedule check every minute) |
| `TIME_SCALE` | 60 if DEMO_MODE else 1 | emulator |
| `MODEL_START` | 2026-07-10T06:00:00Z if DEMO_MODE else now | emulator |

Spring: `spring.datasource.url=jdbc:postgresql://${DB_HOST}:${DB_PORT}/${DB_NAME}?currentSchema=monitoring`,
`spring.jpa.hibernate.ddl-auto=none`, `spring.jpa.properties.hibernate.default_schema=monitoring`,
`spring.flyway.enabled=false` (Flyway runs in its own container). Kafka: String key / String value
serializers; JSON is produced and parsed with `common.kafka.KafkaJson` (no type headers).
Every service has a distinct `group-id` = its service name, `auto-offset-reset=latest`
(except auth-service audit consumer and processing tests.results consumer: `earliest`).

## 4. Time

* The emulator runs a **model clock**: `model_time = MODEL_START + (wall - start_wall) * TIME_SCALE`.
  OPC UA source timestamps are model time. With `DEMO_MODE=true`, one wall second = one model minute,
  one wall minute = one model hour, 24 wall minutes = one model day.
* All telemetry, measurements, calc values, ML residuals, warnings `raised_at`/`hold_until`/`reset_at`
  use **model time** taken from the data (`ts` of messages), never `now()`.
* Hold/reset periods of warning levels are therefore model hours (24 model h = 24 wall min in demo).
* Wall time is used only for: communication supervision (`comm_session`, `system_failure.detected_at`,
  NO_DATA after `channel.max_delay_s` wall seconds), audit, protocols, reports, work orders, test schedule.
* UI and REST "last 24 h" queries are relative to the latest available data timestamp, not to now().

## 5. Identifiers

* `equipmentId` in every Kafka message, REST path and WebSocket topic is the **equipment code**
  (`TSN-1`, `TSN-2`), not the numeric id.
* `channelId` is the numeric `channel.id`.
* `parameterCode` is `parameter.code` (see `common.model.ParameterCodes`).

## 6. OPC UA address space (emulator)

* Endpoint `opc.tcp://asutp-emulator:4840/`, security None, anonymous.
* Namespace URI `urn:electroshop:asutp-emulator` (index 2).
* Folder `Objects/Electroshop/<TSN-id>/`, variables with string NodeIds
  `ns=2;s=Electroshop/<TSN-id>/<Var>` for Var in `I_HV, U_LV, TapPos, TopOil, Ambient, FansOn, Event`.
  These NodeIds are `channel.signal_address` in the seed.
* Every variable except `Event` is written once per wall second with SourceTimestamp = model time and
  StatusCode Good (Bad_SensorFailure... for sensor failure scenarios if any). `Event` is written only when an
  event occurs (JSON `{"type":"SHORT_CIRCUIT","ts":"...","current":19245.0,"durationS":0.3}`).
* `comm_loss`: the server stops writing all values (variables keep their last value and timestamp).
* `sensor_freeze`: TopOil keeps the same value, but its SourceTimestamp keeps advancing (status Good).
* collector subscribes with `DataChangeTrigger.StatusValueTimestamp`, so frozen values still arrive.

## 7. Kafka messages

Records in `common/src/main/java/ru/electroshop/monitoring/common/messages`. Fields of spec section 8
plus documented optional extensions (`text` in telemetry.raw; `k`, `thetaA`, `thetaOCalc`,
`remainingLifePct` in thermal.calc; `failureId`, `equipmentId`, `parameterCode`, `description` in
system.health). JSON keys are exactly the record component names (`E`, `V`, `L` upper case).
Timestamps are ISO-8601 UTC strings (`2026-07-10T06:00:00Z`).

### Flow

```
emulator --OPC UA--> collector --telemetry.raw--> processing --telemetry.valid--> diagnostics --> thermal.calc, alerts
                                                       |                         \-> ml-twin --ml.residual--> diagnostics
                                                       +--> measurement (DB), event (DB)
collector --system.health--> diagnostics (WebSocket /topic/health); processing STORAGE_ERROR -> collector stores it
test --tests.results--> processing --REST /internal/protocols/{id}/validation--> test
test --notifications--> diagnostics (WebSocket /topic/notifications)
all --audit--> auth (audit_log)
```

### processing: minute aggregation

* Per channel, raw values are bucketed by minute of `ts` (model time). A bucket is flushed when a value of a later
  minute arrives on that channel, or when it is older than 5 wall seconds without new values.
* Flushed bucket -> one `telemetry.valid` message: `ts` = minute start, value = mean of valid samples,
  `validity="valid"`; if no valid sample in the minute: `value=null`, `validity="invalid"`,
  `reasonCode` = reason of the last invalid sample; `isCalculated=false`.
* `EVENT` channel: not aggregated; each value creates a row in `event` (type from JSON `type`, value = current).
* Every raw sample (valid or invalid) is stored in `measurement` (`ON CONFLICT DO NOTHING`).

### processing: validity rules (per sample, `validity_rule` of equipment type + parameter)

1. OPC status not `Good` -> `OPC_STATUS`.
2. value outside `[min_value, max_value]` -> `RANGE`.
3. rate: `|v - last_valid_v| / max(dt_minutes, 1) > max_rate_per_min` -> `RATE` (compared to the last **valid**
   value, so a spike flags only the spike sample; `dt` in model minutes; the `max(.,1)` guard keeps the check
   meaningful when samples arrive faster than once per model minute).
4. stuck: value equal (|dv| < 1e-9) to the previous sample for longer than `stuck_hours` (model time) -> `STUCK`
   (all samples until the value changes again).
The first failing check gives the reason.

### diagnostics: thermal calculation (each model minute, each TSN)

* Triggered by `telemetry.valid`. For each equipment it collects `I_HV`, `AMBIENT`, `TOP_OIL` of a minute;
  the minute is computed when all three arrived or a later minute appears (missing values -> last known).
* `K = I_HV / RATED_CURRENT_HV`; constants from `parameter_value` (passport) of the equipment.
* `theta_h` uses the measured `TOP_OIL` when it is valid, otherwise the calculated top-oil temperature
  (`thetaOSource = "calculated"`).
* `L` starts from the last stored `L` calc value, else `INITIAL_WEAR_MIN`; `remaining_life_h = REFERENCE_LIFE_H - L/60`;
  `REMAINING_LIFE_PCT = 100 * remaining / REFERENCE_LIFE_H`.
* Stored in `calc_value` (method `IEC60076_7_DIFF`) for parameters `THETA_H, THETA_O_CALC, V, L, REMAINING_LIFE,
  REMAINING_LIFE_PCT`; ML residual stored as `ML_PREDICTED`, `ML_RESIDUAL_LEVEL` with method `ML_TOPOIL`.

### diagnostics: warning levels (table `rule`)

For each (equipment, parameter) with rules (`THETA_H`, `TOP_OIL`, `ML_RESIDUAL_LEVEL`, `REMAINING_LIFE_PCT`;
`ML_EXCEED_HOURS` rows are only parameters of the ML level and are ignored by diagnostics):
* instantaneous level `l` = highest rule level whose condition holds (`>=` or `<=` threshold), 0 if none.
* state: one open `warning` row (status `active`/`acknowledged`), current level `L`, `hold_until`, last trigger time.
* `l > L` -> level raised immediately; `l == L > 0` -> `hold_until = ts + hold_hours(L)`;
  `0 < l < L` -> lowered to `l` only if `ts >= hold_until`; when `l > 0`, `last_trigger = ts`.
* no trigger (`l == 0`) during `reset_hours` (24 h) since `last_trigger` -> `status = reset`, `reset_at = ts`.
* A level change keeps the same row (update `level`, `value`, `hold_until`); a level raise on an acknowledged
  warning sets it back to `active`. Every create/change is published to `alerts` and `/topic/warnings`.
* `source = 'ml'` with `ml_model_id` (+ `rule_id`) for ML warnings, otherwise `source = 'rule'` with `rule_id`.

### ml-twin

* Hourly window = model hour from `telemetry.valid` minute values (I_HV, AMBIENT, TAP_POS, FANS_ON, TOP_OIL).
* Features (one function `features.build_features` for training and streaming): `K_mean, K_max, theta_a, tap_pos,
  fans_on_share, hour_sin, hour_cos, doy_sin, doy_cos, K_mean_lag1..3, theta_a_lag1..3`. Target `theta_o` (mean TOP_OIL).
* Level thresholds (count of hours with |E| > FIT among the last 6) are read from `rule` rows of `ML_EXCEED_HOURS`.

## 8. REST APIs (through the gateway, prefix `/api`)

Roles: `LAB`, `OPERATOR`, `ENGINEER`, `ADMIN` (V3) and `DEMO` (V4, scenario demonstration). `ADMIN` is allowed
everywhere.

| Prefix | Service | Gateway roles |
| --- | --- | --- |
| `/api/auth/login`, `/api/auth/refresh` | auth | public (refresh needs a valid token) |
| `/api/auth/**` (users, roles) | auth | ADMIN (`/api/auth/me` any) |
| `/api/audit/**`, `/api/admin/**` | auth | ADMIN |
| `/api/admin/system` | answered by api-gateway itself (health of all upstreams) | ADMIN |
| `/api/collector/**` | collector | OPERATOR, ENGINEER, ADMIN |
| `/api/processing/**` | processing | OPERATOR, ENGINEER, ADMIN |
| `/api/tests/**` | test | LAB, ENGINEER, ADMIN |
| `/api/diagnostics/**`, `/ws/**` | diagnostics | any authenticated role |
| `/api/ml/**` | ml-twin (prefix `/api` stripped -> `/ml/**`) | ENGINEER, ADMIN |
| `/api/reports/**`, `/api/work-orders/**` | report | ENGINEER, ADMIN |
| `/api/emulator/**` | asutp-emulator (prefix `/api/emulator` stripped) | DEMO, ADMIN |

Services additionally check roles with `@PreAuthorize`. WebSocket: the browser connects to
`ws(s)://<host>/ws?token=<jwt>` (STOMP over plain WebSocket, no SockJS).

Service-to-service REST (inside the compose network, not exposed by the gateway, no auth):
* processing -> test: `POST http://test-service:8082/internal/protocols/{id}/validation`
  body `{"ok": bool, "remarks": [{"parameterCode": "AIR_HUMIDITY", "reasonCode": "TEST_CONDITIONS", "message": "..."}],
  "notes": [{"parameterCode": "...", "message": "..."}]}` (notes = informative out-of-norm values).
* report -> test: `POST http://test-service:8082/internal/schedule/{equipmentTestTypeId}/next-date`
  body `{"nextDate": "2026-12-20", "workOrderId": 5}`.

The full endpoint list is in `docs/API.md` (each service also serves Swagger UI at `/swagger-ui.html`).

## 9. WebSocket (diagnostics, STOMP endpoint `/ws`)

| Topic | Payload |
| --- | --- |
| `/topic/telemetry/{equipmentId}` | `{"type":"telemetry", ...TelemetryValid}` and `{"type":"thermal", ...ThermalCalc}` and `{"type":"ml", ...MlResidual}` |
| `/topic/warnings` | warning DTO (same shape as `GET /api/diagnostics/warnings`) |
| `/topic/health` | SystemHealth |
| `/topic/notifications` | NotificationMessage |

## 10. Docker images

* Spring services: `<service>/Dockerfile`, build context = repository root (multi-stage: Maven -> JRE 21).
* Python services: `asutp-emulator/Dockerfile`, `ml-twin/Dockerfile`, build context = own directory.
* Optional corporate proxy support at build time: `deploy/certs/*.crt` are trusted, `HTTPS_PROXY` build arg
  is honoured (`deploy/docker-compose.proxy.yml`).
* Health checks: Spring `GET /actuator/health` (bash `/dev/tcp`, no curl in the JRE image), Python `GET /health`.
