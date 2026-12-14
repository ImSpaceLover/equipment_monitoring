-- =====================================================================
--  Подсистема мониторинга и диагностики оборудования электроцеха АЭС
--  Схема базы данных (PostgreSQL 16+; временные ряды - TimescaleDB, см. monitoring_timescale.sql)
--
--  Группы таблиц соответствуют хранилищам DFD:
--    D1  Конфигурация цеха и паспорта оборудования
--    D2  Значения параметров оборудования
--    D3  Протоколы испытаний и график проверок
--    D4  Предупреждения и журнал событий
--    D5  Отчёты и задания на ТО
--    D6  Нормативные и справочные данные
--    +   Пользователи, утверждение документов и электронная подпись
--
--  Модель не привязана к конкретному виду оборудования: состав параметров
--  задаётся для типа оборудования (type_parameter) и для каждой единицы
--  (equipment_parameter), значения хранятся построчно.
--
--  Просмотр: pgAdmin -> правой кнопкой по схеме monitoring -> ERD For Schema.
-- =====================================================================

DROP SCHEMA IF EXISTS monitoring CASCADE;
CREATE SCHEMA monitoring;
SET search_path TO monitoring;

-- =====================================================================
--  Пользователи и роли (нужны для ссылок из остальных таблиц)
-- =====================================================================
CREATE TABLE role (
    id          serial PRIMARY KEY,
    code        varchar(40)  NOT NULL UNIQUE,
    name        varchar(200) NOT NULL
);
COMMENT ON TABLE role IS 'Роли пользователей: персонал испытательных лабораторий, инженер, оперативный персонал, администратор';

CREATE TABLE app_user (
    id          serial PRIMARY KEY,
    login       varchar(60)  NOT NULL UNIQUE,
    full_name   varchar(200) NOT NULL,
    role_id     int          NOT NULL REFERENCES role(id),
    is_active   boolean      NOT NULL DEFAULT true
);
COMMENT ON TABLE app_user IS 'Пользователи системы';

-- =====================================================================
--  D6. Нормативные и справочные данные (на них ссылаются другие группы)
-- =====================================================================
CREATE TABLE regulations (
    id          serial PRIMARY KEY,
    code        varchar(80)  NOT NULL UNIQUE,
    title       varchar(500) NOT NULL,
    edition     varchar(40),
    valid_from  date
);
COMMENT ON TABLE regulations IS 'Нормативные документы (СТО, IEC 60076-7, РБ-136-17, НП-087-11 и др.)';

-- =====================================================================
--  D1. Конфигурация цеха и паспорта оборудования
-- =====================================================================
CREATE TABLE equipment_type (
    id          serial PRIMARY KEY,
    code        varchar(40)  NOT NULL UNIQUE,
    name        varchar(200) NOT NULL,
    description text
);
COMMENT ON TABLE equipment_type IS 'Типы оборудования (трансформатор, двигатель, кабельная линия и т.д.)';

CREATE TABLE parameter (
    id          serial PRIMARY KEY,
    code        varchar(40)  NOT NULL UNIQUE,
    name        varchar(200) NOT NULL,
    unit        varchar(20),
    kind        varchar(12)  NOT NULL CHECK (kind IN ('passport', 'measured', 'calculated', 'test', 'condition')),
    data_type   varchar(10)  NOT NULL DEFAULT 'numeric' CHECK (data_type IN ('numeric', 'text', 'boolean', 'date'))
);
COMMENT ON TABLE parameter IS 'Справочник параметров любого оборудования';
COMMENT ON COLUMN parameter.kind IS 'passport - паспортный, measured - измеряемый, calculated - расчётный, test - результат испытания, condition - условие испытания';

CREATE TABLE type_parameter (
    type_id       int     NOT NULL REFERENCES equipment_type(id),
    parameter_id  int     NOT NULL REFERENCES parameter(id),
    is_required   boolean NOT NULL DEFAULT false,
    display_order int,
    PRIMARY KEY (type_id, parameter_id)
);
COMMENT ON TABLE type_parameter IS 'Набор параметров, установленный для типа оборудования (шаблон)';

CREATE TABLE equipment (
    id              serial PRIMARY KEY,
    type_id         int          NOT NULL REFERENCES equipment_type(id),
    parent_id       int          REFERENCES equipment(id),
    code            varchar(60)  NOT NULL UNIQUE,
    name            varchar(200) NOT NULL,
    location        varchar(300),
    commissioned_at date,
    status          varchar(16)  NOT NULL DEFAULT 'in_service'
                    CHECK (status IN ('in_service', 'reserve', 'repair', 'decommissioned'))
);
COMMENT ON TABLE equipment IS 'Единицы оборудования цеха';
COMMENT ON COLUMN equipment.parent_id IS 'Родительская единица (иерархия: блок - секция - оборудование)';
COMMENT ON COLUMN equipment.location IS 'Расположение оборудования (помещение, отметка, ячейка)';

CREATE TABLE equipment_parameter (
    id            serial PRIMARY KEY,
    equipment_id  int     NOT NULL REFERENCES equipment(id),
    parameter_id  int     NOT NULL REFERENCES parameter(id),
    is_active     boolean NOT NULL DEFAULT true,
    UNIQUE (equipment_id, parameter_id)
);
COMMENT ON TABLE equipment_parameter IS 'Связь единицы оборудования с параметром (создаётся по шаблону типа)';

CREATE TABLE parameter_value (
    id                     bigserial PRIMARY KEY,
    equipment_parameter_id int         NOT NULL REFERENCES equipment_parameter(id),
    value_num              numeric,
    value_text             text,
    valid_from             timestamptz NOT NULL DEFAULT now(),
    valid_to               timestamptz,
    source                 varchar(10) NOT NULL CHECK (source IN ('passport', 'protocol', 'manual')),
    CHECK (value_num IS NOT NULL OR value_text IS NOT NULL),
    CHECK (valid_to IS NULL OR valid_to > valid_from)
);
COMMENT ON TABLE parameter_value IS 'Значения статических (паспортных) параметров с историей изменений';

CREATE TABLE asutp_connection (
    id            serial PRIMARY KEY,
    name          varchar(200) NOT NULL,
    protocol      varchar(40)  NOT NULL,
    address       varchar(200) NOT NULL,
    poll_period_s int          NOT NULL DEFAULT 60 CHECK (poll_period_s > 0),
    is_active     boolean      NOT NULL DEFAULT true
);
COMMENT ON TABLE asutp_connection IS 'Подключения к АСУ ТП (только чтение)';

CREATE TABLE channel (
    id                     serial PRIMARY KEY,
    connection_id          int          NOT NULL REFERENCES asutp_connection(id),
    equipment_parameter_id int          NOT NULL REFERENCES equipment_parameter(id),
    signal_address         varchar(200) NOT NULL,
    scale                  numeric      NOT NULL DEFAULT 1,
    offset_value           numeric      NOT NULL DEFAULT 0,
    max_delay_s            int          NOT NULL DEFAULT 180 CHECK (max_delay_s > 0),
    UNIQUE (connection_id, signal_address)
);
COMMENT ON TABLE channel IS 'Сопоставление сигнала АСУ ТП с параметром единицы оборудования';
COMMENT ON COLUMN channel.max_delay_s IS 'Допустимая задержка поступления данных, после которой фиксируется сбой';

CREATE TABLE validity_rule (
    id               serial PRIMARY KEY,
    type_id          int NOT NULL,
    parameter_id     int NOT NULL,
    min_value        numeric,
    max_value        numeric,
    max_rate_per_min numeric,
    stuck_hours      numeric,
    regulation_id    int REFERENCES regulations(id),
    clause           varchar(40),
    FOREIGN KEY (type_id, parameter_id) REFERENCES type_parameter(type_id, parameter_id)
);
COMMENT ON TABLE validity_rule IS 'Правила проверки достоверности значений: диапазон, скорость изменения, залипание';

-- =====================================================================
--  D6 (продолжение). Методы, уставки, нормы
-- =====================================================================
CREATE TABLE method (
    id            serial PRIMARY KEY,
    code          varchar(40)  NOT NULL UNIQUE,
    name          varchar(300) NOT NULL,
    regulation_id int REFERENCES regulations(id),
    clause        varchar(40),
    version       varchar(20)
);
COMMENT ON TABLE method IS 'Методы расчёта и диагностики (тепловая модель, расчёт износа, ML-модель)';

CREATE TABLE type_method (
    type_id   int     NOT NULL REFERENCES equipment_type(id),
    method_id int     NOT NULL REFERENCES method(id),
    is_active boolean NOT NULL DEFAULT true,
    PRIMARY KEY (type_id, method_id)
);
COMMENT ON TABLE type_method IS 'Методы, применяемые к типу оборудования';

CREATE TABLE rule (
    id            serial PRIMARY KEY,
    type_id       int      NOT NULL,
    parameter_id  int      NOT NULL,
    level         smallint NOT NULL CHECK (level BETWEEN 1 AND 4),
    comparison    varchar(2) NOT NULL DEFAULT '>=' CHECK (comparison IN ('>=', '<=')),
    threshold     numeric  NOT NULL,
    hold_hours    numeric  NOT NULL DEFAULT 0,
    reset_hours   numeric  NOT NULL DEFAULT 24,
    regulation_id int REFERENCES regulations(id),
    clause        varchar(40),
    FOREIGN KEY (type_id, parameter_id) REFERENCES type_parameter(type_id, parameter_id)
);
COMMENT ON TABLE rule IS 'Уставки предупреждений по уровням 1-4 с временем удержания и сброса';

CREATE TABLE ml_model (
    id            serial PRIMARY KEY,
    equipment_id  int  NOT NULL REFERENCES equipment(id),
    method_id     int  NOT NULL REFERENCES method(id),
    version       varchar(20) NOT NULL,
    train_from    timestamptz,
    train_to      timestamptz,
    fit_threshold numeric,
    sigma         numeric,
    file_path     varchar(500),
    is_active     boolean NOT NULL DEFAULT true
);
COMMENT ON TABLE ml_model IS 'Обученные ML-модели и пороги обнаружения отклонений (FIT)';

-- =====================================================================
--  D2. Значения параметров оборудования
-- =====================================================================
CREATE TABLE invalid_reason (
    id    serial PRIMARY KEY,
    code  varchar(40)  NOT NULL UNIQUE,
    name  varchar(200) NOT NULL
);
COMMENT ON TABLE invalid_reason IS 'Причины недостоверности: диапазон, скорость изменения, залипание, несогласованность, признак качества АСУ ТП, условия испытаний';

CREATE TABLE measurement (
    channel_id int         NOT NULL REFERENCES channel(id),
    ts         timestamptz NOT NULL,
    value      numeric,
    validity   varchar(8)  NOT NULL DEFAULT 'valid' CHECK (validity IN ('valid', 'invalid', 'restored')),
    reason_id  int REFERENCES invalid_reason(id),
    PRIMARY KEY (channel_id, ts),
    CHECK (validity <> 'invalid' OR reason_id IS NOT NULL)
);
COMMENT ON TABLE measurement IS 'Временные ряды измерений с признаком достоверности (в эксплуатации - гипертаблица TimescaleDB)';

CREATE TABLE calc_value (
    equipment_parameter_id int         NOT NULL REFERENCES equipment_parameter(id),
    method_id              int         NOT NULL REFERENCES method(id),
    ts                     timestamptz NOT NULL,
    value                  numeric     NOT NULL,
    PRIMARY KEY (equipment_parameter_id, method_id, ts)
);
COMMENT ON TABLE calc_value IS 'Расчётные показатели (температура наиболее нагретой точки, скорость старения, износ и т.п.)';

CREATE TABLE event_type (
    id    serial PRIMARY KEY,
    code  varchar(40)  NOT NULL UNIQUE,
    name  varchar(200) NOT NULL
);
COMMENT ON TABLE event_type IS 'Виды событий, получаемых от АСУ ТП';

CREATE TABLE event (
    id            bigserial PRIMARY KEY,
    equipment_id  int         NOT NULL REFERENCES equipment(id),
    event_type_id int         NOT NULL REFERENCES event_type(id),
    ts            timestamptz NOT NULL,
    value         numeric,
    record_path   varchar(500)
);
COMMENT ON TABLE event IS 'События и осциллограммы (например, сквозные короткие замыкания)';

-- =====================================================================
--  D3. Протоколы испытаний и график проверок
-- =====================================================================
CREATE TABLE instrument (
    id             serial PRIMARY KEY,
    name           varchar(200) NOT NULL,
    serial_no      varchar(60)  NOT NULL UNIQUE,
    verified_until date         NOT NULL
);
COMMENT ON TABLE instrument IS 'Средства измерений и сроки их поверки';

CREATE TABLE test_type (
    id              serial PRIMARY KEY,
    code            varchar(40)  NOT NULL UNIQUE,
    name            varchar(300) NOT NULL,
    laboratory      varchar(12)  NOT NULL CHECK (laboratory IN ('electrical', 'chemical')),
    requires_sample boolean      NOT NULL DEFAULT false,
    regulation_id   int REFERENCES regulations(id),
    clause          varchar(40)
);
COMMENT ON TABLE test_type IS 'Виды испытаний';
COMMENT ON COLUMN test_type.requires_sample IS 'Испытание выполняется по отобранному образцу (например, анализ масла)';

CREATE TABLE test_type_parameter (
    test_type_id int NOT NULL REFERENCES test_type(id),
    parameter_id int NOT NULL REFERENCES parameter(id),
    PRIMARY KEY (test_type_id, parameter_id)
);
COMMENT ON TABLE test_type_parameter IS 'Параметры, определяемые при виде испытания (результаты и условия)';

CREATE TABLE equipment_test_type (
    id            serial PRIMARY KEY,
    equipment_id  int  NOT NULL REFERENCES equipment(id),
    test_type_id  int  NOT NULL REFERENCES test_type(id),
    period_months int  NOT NULL CHECK (period_months > 0),
    last_date     date,
    next_date     date,
    status        varchar(8) NOT NULL DEFAULT 'planned' CHECK (status IN ('planned', 'due', 'overdue', 'done')),
    UNIQUE (equipment_id, test_type_id)
);
COMMENT ON TABLE equipment_test_type IS 'Связь оборудование - вид испытания: периодичность и график проверок';

CREATE TABLE sample (
    id                     serial PRIMARY KEY,
    equipment_test_type_id int         NOT NULL REFERENCES equipment_test_type(id),
    sample_no              varchar(40) NOT NULL UNIQUE,
    taken_at               timestamptz NOT NULL,
    taken_by               int REFERENCES app_user(id),
    note                   text
);
COMMENT ON TABLE sample IS 'Отобранные образцы для испытаний, требующих образца';

CREATE TABLE sample_condition (
    sample_id    int     NOT NULL REFERENCES sample(id),
    parameter_id int     NOT NULL REFERENCES parameter(id),
    value        numeric NOT NULL,
    PRIMARY KEY (sample_id, parameter_id)
);
COMMENT ON TABLE sample_condition IS 'Условия отбора образца (температура, влажность и т.п.)';

CREATE TABLE protocol (
    id                     serial PRIMARY KEY,
    equipment_test_type_id int         NOT NULL REFERENCES equipment_test_type(id),
    sample_id              int REFERENCES sample(id),
    instrument_id          int REFERENCES instrument(id),
    number                 varchar(40) NOT NULL,
    revision               int         NOT NULL DEFAULT 1,
    previous_id            int REFERENCES protocol(id),
    test_date              date        NOT NULL,
    status                 varchar(10) NOT NULL DEFAULT 'draft'
                           CHECK (status IN ('draft', 'needs_fix', 'approved', 'on_signing', 'signed')),
    created_by             int NOT NULL REFERENCES app_user(id),
    created_at             timestamptz NOT NULL DEFAULT now(),
    approved_by            int REFERENCES app_user(id),
    approved_at            timestamptz,
    UNIQUE (number, revision),
    CHECK ((approved_by IS NULL) = (approved_at IS NULL))
);
COMMENT ON TABLE protocol IS 'Протоколы испытаний, формируемые системой; исправление создаёт новую редакцию';
COMMENT ON COLUMN protocol.approved_by IS 'Пользователь, утвердивший протокол (в макете вместо электронной подписи)';
COMMENT ON COLUMN protocol.approved_at IS 'Дата и время утверждения протокола';

CREATE TABLE protocol_condition (
    protocol_id  int     NOT NULL REFERENCES protocol(id),
    parameter_id int     NOT NULL REFERENCES parameter(id),
    value        numeric NOT NULL,
    PRIMARY KEY (protocol_id, parameter_id)
);
COMMENT ON TABLE protocol_condition IS 'Условия проведения испытания (температура изоляции, влажность и т.п.)';

CREATE TABLE test_result (
    id                     bigserial PRIMARY KEY,
    protocol_id            int NOT NULL REFERENCES protocol(id),
    equipment_parameter_id int NOT NULL REFERENCES equipment_parameter(id),
    value_num              numeric,
    value_text             text,
    validity               varchar(8) NOT NULL DEFAULT 'valid' CHECK (validity IN ('valid', 'invalid')),
    reason_id              int REFERENCES invalid_reason(id),
    UNIQUE (protocol_id, equipment_parameter_id),
    CHECK (value_num IS NOT NULL OR value_text IS NOT NULL),
    CHECK (validity <> 'invalid' OR reason_id IS NOT NULL)
);
COMMENT ON TABLE test_result IS 'Результаты испытаний по параметрам';

CREATE TABLE test_norm (
    id            serial PRIMARY KEY,
    test_type_id  int NOT NULL REFERENCES test_type(id),
    type_id       int NOT NULL REFERENCES equipment_type(id),
    parameter_id  int NOT NULL REFERENCES parameter(id),
    min_value     numeric,
    max_value     numeric,
    regulation_id int REFERENCES regulations(id),
    clause        varchar(40),
    UNIQUE (test_type_id, type_id, parameter_id)
);
COMMENT ON TABLE test_norm IS 'Нормы результатов испытаний для типа оборудования';

CREATE TABLE test_condition (
    id            serial PRIMARY KEY,
    test_type_id  int NOT NULL REFERENCES test_type(id),
    parameter_id  int NOT NULL REFERENCES parameter(id),
    min_value     numeric,
    max_value     numeric,
    regulation_id int REFERENCES regulations(id),
    clause        varchar(40),
    UNIQUE (test_type_id, parameter_id)
);
COMMENT ON TABLE test_condition IS 'Допустимые условия проведения испытаний (проверка достоверности результатов)';

-- =====================================================================
--  D4. Предупреждения и журнал событий
-- =====================================================================
CREATE TABLE warning (
    id           bigserial PRIMARY KEY,
    equipment_id int         NOT NULL REFERENCES equipment(id),
    source       varchar(10) NOT NULL CHECK (source IN ('rule', 'ml', 'test_norm')),
    rule_id      int REFERENCES rule(id),
    ml_model_id  int REFERENCES ml_model(id),
    test_norm_id int REFERENCES test_norm(id),
    level        smallint    NOT NULL CHECK (level BETWEEN 1 AND 4),
    value        numeric,
    raised_at    timestamptz NOT NULL DEFAULT now(),
    hold_until   timestamptz,
    reset_at     timestamptz,
    status       varchar(12) NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'acknowledged', 'reset')),
    ack_user_id  int REFERENCES app_user(id),
    ack_at       timestamptz,
    CHECK ((source = 'rule' AND rule_id IS NOT NULL) OR (source = 'ml' AND ml_model_id IS NOT NULL)
           OR (source = 'test_norm' AND test_norm_id IS NOT NULL))
);
COMMENT ON TABLE warning IS 'Предупреждения о состоянии оборудования';

CREATE TABLE system_failure (
    id            bigserial PRIMARY KEY,
    kind          varchar(12) NOT NULL CHECK (kind IN ('connection', 'sensor', 'storage', 'other')),
    connection_id int REFERENCES asutp_connection(id),
    channel_id    int REFERENCES channel(id),
    description   text,
    detected_at   timestamptz NOT NULL DEFAULT now(),
    resolved_at   timestamptz,
    confirmed_by  int REFERENCES app_user(id),
    status        varchar(10) NOT NULL DEFAULT 'open' CHECK (status IN ('open', 'resolved', 'closed'))
);
COMMENT ON TABLE system_failure IS 'Сбои ИС: связь с АСУ ТП, датчик, хранилище';

CREATE TABLE comm_session (
    id               bigserial PRIMARY KEY,
    connection_id    int         NOT NULL REFERENCES asutp_connection(id),
    connected_at     timestamptz NOT NULL,
    disconnected_at  timestamptz,
    last_packet_at   timestamptz,
    packets_received bigint      NOT NULL DEFAULT 0
);
COMMENT ON TABLE comm_session IS 'Журнал сеансов связи с АСУ ТП';

-- =====================================================================
--  D5. Отчёты и задания на ТО
-- =====================================================================
CREATE TABLE report (
    id          serial PRIMARY KEY,
    period_from date        NOT NULL,
    period_to   date        NOT NULL,
    status      varchar(10) NOT NULL DEFAULT 'draft' CHECK (status IN ('draft', 'approved')),
    revision    int         NOT NULL DEFAULT 1,
    file_path   varchar(500),
    created_by  int NOT NULL REFERENCES app_user(id),
    created_at  timestamptz NOT NULL DEFAULT now(),
    approved_by int REFERENCES app_user(id),
    approved_at timestamptz,
    CHECK (period_to >= period_from),
    CHECK ((approved_by IS NULL) = (approved_at IS NULL))
);
COMMENT ON TABLE report IS 'Отчёты о диагностике оборудования';

CREATE TABLE report_equipment (
    report_id    int NOT NULL REFERENCES report(id),
    equipment_id int NOT NULL REFERENCES equipment(id),
    PRIMARY KEY (report_id, equipment_id)
);
COMMENT ON TABLE report_equipment IS 'Оборудование, включённое в отчёт';

CREATE TABLE work_order (
    id                     serial PRIMARY KEY,
    report_id              int REFERENCES report(id),
    equipment_id           int         NOT NULL REFERENCES equipment(id),
    kind                   varchar(12) NOT NULL CHECK (kind IN ('maintenance', 'extra_test')),
    equipment_test_type_id int REFERENCES equipment_test_type(id),
    text                   text        NOT NULL,
    due_date               date,
    status                 varchar(12) NOT NULL DEFAULT 'issued'
                           CHECK (status IN ('issued', 'in_progress', 'done', 'cancelled')),
    created_by             int NOT NULL REFERENCES app_user(id),
    created_at             timestamptz NOT NULL DEFAULT now(),
    CHECK (kind <> 'extra_test' OR equipment_test_type_id IS NOT NULL)
);
COMMENT ON TABLE work_order IS 'Задания на техническое обслуживание и внеочередные испытания';

-- =====================================================================
--  Электронная подпись и аудит
-- =====================================================================
CREATE TABLE certificate (
    id         serial PRIMARY KEY,
    user_id    int         NOT NULL REFERENCES app_user(id),
    serial_no  varchar(80) NOT NULL UNIQUE,
    valid_from date        NOT NULL,
    valid_to   date        NOT NULL,
    revoked_at timestamptz,
    CHECK (valid_to > valid_from)
);
COMMENT ON TABLE certificate IS 'Сертификаты электронной подписи пользователей';

CREATE TABLE signature (
    id             bigserial PRIMARY KEY,
    protocol_id    int REFERENCES protocol(id),
    report_id      int REFERENCES report(id),
    work_order_id  int REFERENCES work_order(id),
    user_id        int         NOT NULL REFERENCES app_user(id),
    certificate_id int         NOT NULL REFERENCES certificate(id),
    signer_role    varchar(10) NOT NULL CHECK (signer_role IN ('executor', 'approver')),
    signed_at      timestamptz NOT NULL DEFAULT now(),
    CHECK (num_nonnulls(protocol_id, report_id, work_order_id) = 1)
);
COMMENT ON TABLE signature IS 'Электронные подписи протоколов, отчётов и заданий';

CREATE TABLE audit_log (
    id          bigserial PRIMARY KEY,
    user_id     int REFERENCES app_user(id),
    ts          timestamptz NOT NULL DEFAULT now(),
    action      varchar(40) NOT NULL,
    object_type varchar(40) NOT NULL,
    object_id   bigint,
    details     jsonb
);
COMMENT ON TABLE audit_log IS 'Журнал аудита действий пользователей';

-- =====================================================================
--  Индексы для частых выборок
-- =====================================================================
CREATE INDEX ix_measurement_ts           ON measurement (ts);
CREATE INDEX ix_calc_value_ts            ON calc_value (ts);
CREATE INDEX ix_event_equipment_ts       ON event (equipment_id, ts);
CREATE INDEX ix_warning_equipment_status ON warning (equipment_id, status);
CREATE INDEX ix_test_result_protocol     ON test_result (protocol_id);
CREATE INDEX ix_equipment_test_next      ON equipment_test_type (next_date);
CREATE INDEX ix_failure_status           ON system_failure (status);
CREATE INDEX ix_audit_ts                 ON audit_log (ts);
