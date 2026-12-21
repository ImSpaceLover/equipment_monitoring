# Мониторинг ТСН — monitoring & diagnostics of station-service transformers

Monitoring and diagnostics subsystem for the NPP electroshop station-service transformers TSN-1 and TSN-2:
telemetry collection from the I&C system (OPC UA), validity checks, IEC 60076-7 thermal model (hot spot,
ageing, wear, remaining life), an ML digital twin of the top-oil temperature, warnings, periodic tests with
protocols, daily condition reports and work orders. The full task is in [docs/spec/SPEC.md](docs/spec/SPEC.md).

## Quick start

Requirements: Docker with Compose v2, ~8 GB RAM for Docker, internet access for the first build.

**Windows:** install [Docker Desktop](https://docs.docker.com/desktop/setup/install/windows-install/) with the
WSL 2 backend, start it, wait until it says "Engine running", then open a **new** terminal (PowerShell or Git Bash)
so that `docker` is on the `PATH`; `docker version` must show both Client and Server. Give WSL 2 at least 8 GB
(Docker Desktop → Settings → Resources, or `memory=8GB` under `[wsl2]` in `%UserProfile%\.wslconfig`).
The repository forces LF line endings (`.gitattributes`); if you cloned it before that file existed, re-checkout
once: `git rm -rq --cached . && git reset --hard`.

```bash
cd deploy
docker compose up --build
```

The first build takes 10–20 minutes (Maven, npm and pip downloads). Afterwards the stack starts in a few
minutes: `flyway` applies the migrations, `kafka-init` creates the topics, `ml-twin` trains a model for each
TSN on synthetic data if none is active yet. All values have defaults, so no `.env` is needed;
to override something, copy `deploy/.env.example` to `deploy/.env`.

Open http://localhost:3000 and log in with one of the demo accounts below.

`DEMO_MODE=true` (the default) runs the emulator 60× faster (1 s = 1 model minute, the model clock starts on
2026-07-10 06:00 UTC so that the overload scenario reaches 110 °C), and runs the ML check and the test-schedule
check every minute. Set `DEMO_MODE=false` for real time.

To stop: `docker compose down`; to also wipe the database, models, reports and backups: `docker compose down -v`.

## Ports

| Port | Service | Notes |
| --- | --- | --- |
| 3000 | frontend | web UI (nginx; proxies `/api` and `/ws` to the gateway) |
| 8080 | api-gateway | REST `/api/**` (see [docs/API.md](docs/API.md)), STOMP over WebSocket `/ws?token=<JWT>` |
| 4840 | asutp-emulator | OPC UA server `opc.tcp://localhost:4840/` |
| 8090 | asutp-emulator | REST: `/health`, `/state`, `/scenarios`, `POST /scenarios/{name}/start?tsn=TSN-1` |
| 5050 | pgAdmin | login `admin@example.org` / `admin`; the `monitoring` server is preconfigured (password `monitoring`) |
| 8089 | Kafka UI | topics and messages |

Everything else (PostgreSQL, Kafka, the Spring services 8081–8087, ml-twin 8085) is reachable only inside
the compose network; each Spring service serves its OpenAPI description at `/v3/api-docs` and Swagger UI at `/swagger-ui.html`.

## Demo accounts

| Login / password | Role | Main screen |
| --- | --- | --- |
| `operator` / `operator` | operational staff | summary per TSN (location, link, key values, warning level), I&C channel status, communication failures, sessions |
| `lab` / `lab` | test laboratory staff | equipment with its location and next test, test schedule, protocol entry, validation remarks, measuring instruments, PDF |
| `engineer` / `engineer` | electroshop engineer | TSN cards, charts, warnings, step-by-step calculation with substituted values, equipment history, reports, work orders, settings |
| `admin` / `admin` | administrator | system overview, users, SQL browser, audit log, backups and all other screens |
| `demo` / `demo` | scenario demonstration | starts emulator scenarios and watches the warnings they cause (read-only) |

## User interface

See [the Russian guide to role workflows and GUI checks](docs/GUI.md).

- **Состояние ТСН → Предупреждения** defaults to active warnings, highest level first. Use **Только ML** to
  isolate model deviations. Acknowledging a warning moves it to **Квитированные**. The card still shows the
  actual ML reading. A higher warning level requires a new acknowledgement.
- **Администрирование → База данных SQL** lists monitoring tables and runs bounded, read-only single-table
  queries. The separate **Открыть pgAdmin** link uses this host on port 5050 by default. Set `PGADMIN_URL` in
  `deploy/.env` for a reverse proxy. pgAdmin runs in server mode and requires its own login. Replace all demo
  credentials before real use and keep pgAdmin accessible only to authorized database administrators.
- Operators can isolate delayed or silent channels. Laboratory staff can filter by overdue and upcoming tests,
  draft protocols and protocols needing corrections. Administrators can search accounts by name, login or role.

- Equipment is shown as ТСН-1 / ТСН-2; parameters, units, statuses, laboratories, audit actions and model versions
  are shown in words (`frontend/src/utils/labels.ts`). The codes stay unchanged in the APIs.
- **Полный расчёт** (engineer) shows every IEC 60076-7 step as formula → substituted values → result; the browser
  recomputes each step and marks a step that does not match the server value.
- **История оборудования** (engineer) shows the whole stored period of one TSN (charts, maximum temperatures,
  warnings, ASU TP events, test protocols, work orders, I&C failures).
- The ML model is explained where its results appear: a short hint on the TSN card and in the warnings feed, and
  a «Что делает ML-модель и как читать её результаты» panel above the ML charts and in **Настройка → ML-модели**.
- Layout works from 375 px wide: tables scroll horizontally inside their card, the header shrinks to icons.

## Demo scenarios

Log in as `demo` (or `admin`), open **Демонстрация сценариев** and start a scenario for TSN-1 or TSN-2 (or call the emulator REST
API on port 8090):

| Scenario | What happens |
| --- | --- |
| `overload` | K = 1.3 for 3 model hours: the hot spot rises above 110 °C, warning level 1 and up |
| `fan_failure` | fans report "on" but cooling is ONAN: the ML residual grows, warning "deviation from model" |
| `sensor_freeze` | TopOil is stuck: values become `invalid` (STUCK), the thermal model uses calculated oil temperature |
| `comm_loss` | the server stops updating a TSN: the operator sees an I&C failure within 10 s |
| `spike`, `short_circuit` | a single implausible TopOil value; a short-circuit event in the Event channel |

## Architecture

```
asutp-emulator (OPC UA) ──► collector-service ──► telemetry.raw ──► processing-service ──► telemetry.valid
                                    │                                      │  measurement, invalid reasons
                                    └─► system.health (failures)           ▼
test-service ──► tests.results ──► processing-service          diagnostics-service ──► thermal.calc, alerts
      ▲                                                                │   (IEC 60076-7, warnings, WebSocket)
      │                                                ml-twin ◄───────┘  ──► ml.residual
lab UI │                                                (LightGBM residual model, FIT, ML levels)
       └─ report-service (daily report PDF/DOCX, work orders)    auth-service (JWT, users, audit, backups)
                         all REST/WS via api-gateway ◄── frontend (React)
```

| Directory | Contents |
| --- | --- |
| `common/` | shared Java library: Kafka message records, topics, JWT, security auto-configuration, audit publisher, thermal model |
| `collector-service/` | OPC UA client (Eclipse Milo), channel supervision, communication failures and sessions |
| `processing-service/` | validity rules (range, rate, stuck, bad status), minute aggregation, test-result validation |
| `diagnostics-service/` | thermal model, warning-level state machine, explanations, STOMP WebSocket `/ws` |
| `test-service/` | test schedule, protocols, revisions, approval, protocol PDF, reminders |
| `report-service/` | condition reports (PDF, DOCX), recommendations, work orders |
| `auth-service/` | login, refresh, users, audit log, backups (with the `backup-agent` sidecar) |
| `api-gateway/` | Spring Cloud Gateway: routing, JWT check, role-based access |
| `asutp-emulator/` | Python OPC UA server with the plant thermal model and scenarios |
| `ml-twin/` | Python ML twin: synthetic data, training, streaming residuals, report |
| `frontend/` | React 18 + Vite + Ant Design + ECharts |
| `db/` | Flyway migrations `V1` (schema, as given), `V2` (TimescaleDB, as given), `V3` (seed) and helpers |
| `deploy/` | `docker-compose.yml`, `.env.example`, proxy override, pgAdmin config |
| `scripts/` | end-to-end acceptance |
| `docs/` | [DECISIONS.md](docs/DECISIONS.md), [API.md](docs/API.md), [ML_REPORT.md](docs/ML_REPORT.md), [DESIGN.md](docs/DESIGN.md) |

Telemetry and warnings are in **model time** (the emulator clock); supervision, audit, protocols and reports
are in wall time. Every screen and report section says which time base it shows.

## ML model training

The twin trains automatically on first start. To retrain on synthetic data (a new model version becomes active,
`docs/ML_REPORT.md` and its charts in `docs/img/` are rewritten):

```bash
cd deploy
docker compose run --rm ml-twin python -m mltwin.train --tsn TSN-1 --synthetic
```

Other options: `--all`, `--measurements --from ... --to ...` (train on stored measurements), `--days`, `--seed`.
The engineer can also retrain from **Настройка → ML-модель** (`POST /api/ml/train`).

## Tests

Java (unit tests, and integration tests with Testcontainers: TimescaleDB and Kafka; Docker must be running):

```bash
mvn verify
```

Python:

```bash
cd asutp-emulator && pip install -r requirements-dev.txt && pytest
```

```bash
cd ml-twin && pip install -r requirements-dev.txt && pytest
```

Frontend type check and build (see [GUI checks](docs/GUI.md#проверка-интерфейса) for the Playwright smoke test):

```bash
cd frontend && npm ci && npm run build
```

Required coverage from the spec (section 11): thermal model reference values and the `dt < tau_w/2` check
(`common/.../ThermalModelTest`), validity rules (`processing-service/.../ValidityCheckerTest`), warning levels and
hold times (`diagnostics-service/.../WarningLevelStateTest`), ML levels and identical features in training and
streaming (`ml-twin/tests/test_levels.py`, `test_features.py`); integration: `telemetry.raw → telemetry.valid →
measurement` (`ProcessingIT`), humidity 80 % → `needs_fix` with a remark and approval → `next_date`
(`test-service/.../ProtocolFlowIT`).

## End-to-end acceptance

`scripts/acceptance.sh` runs the 9 steps of spec section 11 against the compose stack (REST through the gateway
and STOMP over WebSocket, like the browser). It creates its own virtualenv in `scripts/acceptance/.venv`.

```bash
scripts/acceptance.sh
```

That builds and starts the stack and runs all steps; the fan-failure step can take up to 30 minutes.
Variants: `--skip-up` for a stack that is already running, `--steps 3,7` or `--steps 2-9` for selected steps.
The last run, from a clean state (`docker compose down -v`, then `scripts/acceptance.sh`), passed all 9 steps:

```
PASS  1. docker compose up --build: all containers healthy, ML model active for both TSN
PASS  2. login engineer: cards of both TSN update without reload
PASS  3. overload: hot-spot grows, warning at 110 degC in the UI within 2 s after the calculation
PASS  4. fan_failure: ML residual level reaches >= 1, warning 'deviation from model'
PASS  5. sensor_freeze: TopOil marked invalid (stuck), calculation switches to calculated oil temperature
PASS  6. comm_loss: IS failure visible to the operator within 10 s
PASS  7. lab: humidity 80 % -> remark; after the fix the protocol is approved and the PDF opens
PASS  8. daily report: PDF and DOCX contain the warnings of scenarios 3-5
PASS  9. docker compose run --rm ml-twin python -m mltwin.train --tsn TSN-1 --synthetic
```

## Configuration

All settings are environment variables, listed with their defaults in [deploy/.env.example](deploy/.env.example):
database credentials, `JWT_SECRET` (HS256 key, at least 32 characters), `DEMO_MODE`, `TIME_SCALE`, `MODEL_START`,
`JAVA_OPTS`, pgAdmin login and `BUILD_HTTPS_PROXY`. The defaults are demo values: change the passwords and
`JWT_SECRET` for any real use. The ml-twin service additionally honours `ML_FIT_MODE` (`spec` — the spec formula
`mean(|E|) + 4 std(|E|)`, the default; `calibrated` — a GPD threshold for the target false-alarm rate, a deviation
from the spec, DECISIONS 60) and `ML_TARGET_FA_PER_MONTH` (default `0.5`), plus `ML_TSNS`, `ML_DEFAULT_DAYS`,
`ML_DEFAULT_SEED` for training.

### Building behind an HTTPS proxy

If downloads during the build must go through a proxy with its own CA (corporate networks, sandboxes), put the
CA certificate(s) as `deploy/certs/*.crt` (ignored by git) and use the override file:

```bash
cd deploy
BUILD_HTTPS_PROXY=http://127.0.0.1:3128 docker compose -f docker-compose.yml -f docker-compose.proxy.yml up --build
```

## Известные ограничения (known limitations)

- **ML false-alarm target not met in the default mode.** On the labelled synthetic test set the twin meets
  MAE ≤ 1.5 °C (0.03 °C) and recall ≥ 90 % (100 %), but the spec threshold gives 1.20 (TSN-1) and 1.09 (TSN-2)
  false alarms per month against a target of ≤ 1 — pooled over 20 runs (2 ТСН × 10 seeds × 365 days):
  **1.14 per month, 90 % CI 1.02–1.28**. About 1.1 per month is measurement noise: with Gaussian noise the spec's
  threshold `FIT = mean(|E|) + 4 std(|E|)` lies at about 3.2 σ of E, and a level-1 warning needs only one hour
  above it. The opt-in **calibrated threshold** (`ML_FIT_MODE=calibrated`, DECISIONS 60 — a deviation from the
  spec formula) reaches **0.89 per month, 90 % CI 0.79–1.01** with recall 100 % and the same delay, but its upper
  CI still touches 1.0 and the internal target of 0.5 per month is not reached (the GPD tail extrapolation from
  ~1300 validation hours underestimates the needed quantile). Details, the per-mode tables and the alarm list are
  in [docs/ML_REPORT.md](docs/ML_REPORT.md) and [docs/ml_multiseed.json](docs/ml_multiseed.json).
- **ML threshold fitted to synthetic noise.** The synthetic plant follows the same IEC 60076-7 equation the model
  integrates, so FIT is only about 0.13 °C. A model trained on real measurements (`source: measurements`) gets a
  FIT from real sensor errors. The first ML result after a start or a data gap longer than 3 h comes after a 4 h
  warm-up of the thermal state.
- **Model clock restarts with the emulator.** In demo mode the model clock starts at `MODEL_START` whenever
  `asutp-emulator` starts, so restarting only the emulator replays model time that is already in the database.
  For a clean, reproducible demo restart the whole stack with `docker compose down -v && docker compose up`.
- **Demo-grade security.** Default passwords and the JWT key are public demo values; there is no TLS, JWTs are
  stateless (logging out does not revoke a token before it expires), and WebSocket upgrades are accepted from any origin (the WebSocket is
  authenticated by the JWT, see DECISIONS 48). Spring Boot logs a "generated security password" line at startup;
  that default user is never used.
- **Single-node infrastructure.** One Kafka broker with one partition per topic and one PostgreSQL instance; no
  high availability. Backups are `pg_dump` files in the `backups` volume, created on request by the admin.
- **Docker Hub limits.** A build from scratch pulls several base images; anonymous Docker Hub rate limits
  (HTTP 429) can interrupt it — rerun the build later or `docker login`.
- Not implemented on purpose (out of scope per the spec): electronic signature (a protocol is approved with a
  button), integration with a real I&C system, IEC 60870-5-104, cloud deployment, mobile app.

Design decisions for points the spec left open are listed in [docs/DECISIONS.md](docs/DECISIONS.md).
