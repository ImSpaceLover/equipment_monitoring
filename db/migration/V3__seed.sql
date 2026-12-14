-- =====================================================================
--  Migration V3: demo seed data (spec section 9) and the password hash column for auth-service.
--  All references are resolved by code, never by numeric id.
-- =====================================================================
SET search_path TO monitoring;

-- auth-service stores BCrypt password hashes (schema V1 has no column for them; see docs/DECISIONS.md)
ALTER TABLE app_user ADD COLUMN password_hash varchar(100);
COMMENT ON COLUMN app_user.password_hash IS 'BCrypt-хеш пароля (auth-service)';

-- ---------------------------------------------------------------------
-- Roles and demo users (login = password)
-- ---------------------------------------------------------------------
INSERT INTO role (code, name) VALUES
    ('LAB',      'Персонал испытательных лабораторий'),
    ('OPERATOR', 'Оперативный персонал'),
    ('ENGINEER', 'Инженер электроцеха'),
    ('ADMIN',    'Администратор');

INSERT INTO app_user (login, full_name, role_id, password_hash)
SELECT v.login, v.full_name, r.id, v.hash
FROM (VALUES
    ('lab',      'Иванова А. С. (лаборатория)',   'LAB',      '$2a$10$JDDawVhxvyBBlZBEI/kkGua98c4d.wjEe8KAbEvpeXSewVek24DK2'),
    ('operator', 'Петров В. Н. (оперативный персонал)', 'OPERATOR', '$2a$10$9IwWbMcqr.EotQIv9tiO1eXRZ6Mq/jiU7HlwFRQDCYb1m2ERUpCXe'),
    ('engineer', 'Сидоров К. П. (инженер электроцеха)', 'ENGINEER', '$2a$10$rxfRLzDE43yNOawPmJsCB.qeJLiDMIG2urYwZVLsYo2yaSYMD1ase'),
    ('admin',    'Администратор системы',        'ADMIN',    '$2a$10$dEKznlGlt2/nG6TBdKBOauqipkmuMTo7ZYfacurOfhz07Er7ABPNe')
) AS v(login, full_name, role_code, hash)
JOIN role r ON r.code = v.role_code;

-- ---------------------------------------------------------------------
-- Regulations
-- ---------------------------------------------------------------------
INSERT INTO regulations (code, title, edition, valid_from) VALUES
    ('IEC 60076-7:2018', 'Power transformers - Part 7: Loading guide for mineral-oil-immersed power transformers', '2018', DATE '2018-01-25'),
    ('СТО 34.01-23.1-001-2026', 'Объём и нормы испытаний электрооборудования', '2026', DATE '2026-01-01'),
    ('РБ-136-17', 'Рекомендации по оценке технического состояния и остаточного ресурса электрооборудования АЭС', '2017', DATE '2017-01-01');

-- ---------------------------------------------------------------------
-- Equipment type and parameters
-- ---------------------------------------------------------------------
INSERT INTO equipment_type (code, name, description) VALUES
    ('TSN', 'Рабочий трансформатор собственных нужд', 'Трёхфазный масляный трансформатор 80 МВА, 24/10,5 кВ, охлаждение ONAF');

INSERT INTO parameter (code, name, unit, kind, data_type) VALUES
    -- measured (OPC UA)
    ('I_HV',               'Ток обмотки ВН',                                   'A',     'measured',   'numeric'),
    ('U_LV',               'Напряжение НН',                                    'kV',    'measured',   'numeric'),
    ('TAP_POS',            'Положение РПН',                                    NULL,    'measured',   'numeric'),
    ('TOP_OIL',            'Температура верхних слоёв масла',                  'degC',  'measured',   'numeric'),
    ('AMBIENT',            'Температура наружного воздуха',                    'degC',  'measured',   'numeric'),
    ('FANS_ON',            'Вентиляторы дутья включены',                       NULL,    'measured',   'boolean'),
    ('EVENT',              'Событие АСУ ТП (JSON)',                            NULL,    'measured',   'text'),
    -- calculated
    ('THETA_H',            'Температура наиболее нагретой точки обмотки',      'degC',  'calculated', 'numeric'),
    ('THETA_O_CALC',       'Расчётная температура верхних слоёв масла',        'degC',  'calculated', 'numeric'),
    ('V',                  'Относительная скорость старения изоляции',         NULL,    'calculated', 'numeric'),
    ('L',                  'Накопленный износ изоляции',                       'min',   'calculated', 'numeric'),
    ('REMAINING_LIFE',     'Остаточный ресурс изоляции',                       'h',     'calculated', 'numeric'),
    ('REMAINING_LIFE_PCT', 'Остаточный ресурс изоляции, доля опорного срока',  '%',     'calculated', 'numeric'),
    ('ML_PREDICTED',       'Прогноз температуры масла ML-моделью',             'degC',  'calculated', 'numeric'),
    ('ML_RESIDUAL_LEVEL',  'Уровень расхождения ML-модели',                    NULL,    'calculated', 'numeric'),
    ('ML_EXCEED_HOURS',    'Число часов превышения FIT из последних 6',        'h',     'calculated', 'numeric'),
    -- passport
    ('RATED_POWER_MVA',    'Номинальная мощность',                             'MVA',   'passport',   'numeric'),
    ('RATED_VOLTAGE_HV_KV','Номинальное напряжение ВН',                        'kV',    'passport',   'numeric'),
    ('RATED_VOLTAGE_LV_KV','Номинальное напряжение НН',                        'kV',    'passport',   'numeric'),
    ('RATED_CURRENT_HV',   'Номинальный ток обмотки ВН',                       'A',     'passport',   'numeric'),
    ('COOLING',            'Система охлаждения',                               NULL,    'passport',   'text'),
    ('R',                  'Отношение потерь КЗ к потерям ХХ',                 NULL,    'passport',   'numeric'),
    ('DELTA_THETA_OR',     'Превышение температуры масла над воздухом при номинальном токе', 'K', 'passport', 'numeric'),
    ('H_GR',               'Градиент наиболее нагретой точки H*g_r',           'K',     'passport',   'numeric'),
    ('X',                  'Показатель степени масла x',                       NULL,    'passport',   'numeric'),
    ('Y',                  'Показатель степени обмотки y',                     NULL,    'passport',   'numeric'),
    ('K11',                'Тепловая константа k11',                           NULL,    'passport',   'numeric'),
    ('K21',                'Тепловая константа k21',                           NULL,    'passport',   'numeric'),
    ('K22',                'Тепловая константа k22',                           NULL,    'passport',   'numeric'),
    ('TAU_O',              'Постоянная времени масла',                         'min',   'passport',   'numeric'),
    ('TAU_W',              'Постоянная времени обмотки',                       'min',   'passport',   'numeric'),
    ('DT_MIN',             'Шаг теплового расчёта',                            'min',   'passport',   'numeric'),
    ('REFERENCE_LIFE_H',   'Опорный срок службы изоляции',                     'h',     'passport',   'numeric'),
    ('INITIAL_WEAR_MIN',   'Износ изоляции на момент ввода системы',           'min',   'passport',   'numeric'),
    -- test results
    ('INSULATION_R',       'Сопротивление изоляции обмоток R60',               'MOhm',  'test',       'numeric'),
    ('TG_DELTA',           'Тангенс угла диэлектрических потерь изоляции',     '%',     'test',       'numeric'),
    ('OIL_BREAKDOWN_V',    'Пробивное напряжение масла',                       'kV',    'test',       'numeric'),
    ('OIL_MOISTURE',       'Влагосодержание масла',                            'g/t',   'test',       'numeric'),
    -- test conditions
    ('INSULATION_TEMP',    'Температура изоляции при испытании',               'degC',  'condition',  'numeric'),
    ('AIR_HUMIDITY',       'Относительная влажность воздуха при испытании',    '%',     'condition',  'numeric');

INSERT INTO type_parameter (type_id, parameter_id, is_required, display_order)
SELECT t.id, p.id, p.kind IN ('measured', 'passport'), row_number() OVER (ORDER BY p.id)
FROM equipment_type t CROSS JOIN parameter p
WHERE t.code = 'TSN';

-- ---------------------------------------------------------------------
-- Equipment: two TSN
-- ---------------------------------------------------------------------
INSERT INTO equipment (type_id, code, name, location, commissioned_at, status)
SELECT t.id, v.code, v.name, v.location, v.commissioned, 'in_service'
FROM equipment_type t,
     (VALUES ('TSN-1', 'Рабочий ТСН-1 (10BBT01)', 'Энергоблок 1, ОРУ, ячейка 1', DATE '2012-06-01'),
             ('TSN-2', 'Рабочий ТСН-2 (10BBT02)', 'Энергоблок 1, ОРУ, ячейка 2', DATE '2012-06-01')) AS v(code, name, location, commissioned)
WHERE t.code = 'TSN';

INSERT INTO equipment_parameter (equipment_id, parameter_id, is_active)
SELECT e.id, tp.parameter_id, true
FROM equipment e JOIN type_parameter tp ON tp.type_id = e.type_id;

-- Passport values (IEC 60076-7 constants of section 6.1 of the spec)
INSERT INTO parameter_value (equipment_parameter_id, value_num, value_text, valid_from, source)
SELECT ep.id, v.num, v.txt, TIMESTAMPTZ '2012-06-01 00:00:00+00', 'passport'
FROM (VALUES
    ('TSN-1', 'RATED_POWER_MVA', 80::numeric, NULL),
    ('TSN-1', 'RATED_VOLTAGE_HV_KV', 24, NULL),
    ('TSN-1', 'RATED_VOLTAGE_LV_KV', 10.5, NULL),
    ('TSN-1', 'RATED_CURRENT_HV', 1924.5, NULL),
    ('TSN-1', 'COOLING', NULL, 'ONAF'),
    ('TSN-1', 'R', 6, NULL),
    ('TSN-1', 'DELTA_THETA_OR', 45, NULL),
    ('TSN-1', 'H_GR', 26, NULL),
    ('TSN-1', 'X', 0.8, NULL),
    ('TSN-1', 'Y', 1.3, NULL),
    ('TSN-1', 'K11', 0.5, NULL),
    ('TSN-1', 'K21', 2.0, NULL),
    ('TSN-1', 'K22', 2.0, NULL),
    ('TSN-1', 'TAU_O', 150, NULL),
    ('TSN-1', 'TAU_W', 7, NULL),
    ('TSN-1', 'DT_MIN', 1, NULL),
    ('TSN-1', 'REFERENCE_LIFE_H', 180000, NULL),
    ('TSN-1', 'INITIAL_WEAR_MIN', 4320000, NULL),
    ('TSN-2', 'RATED_POWER_MVA', 80, NULL),
    ('TSN-2', 'RATED_VOLTAGE_HV_KV', 24, NULL),
    ('TSN-2', 'RATED_VOLTAGE_LV_KV', 10.5, NULL),
    ('TSN-2', 'RATED_CURRENT_HV', 1924.5, NULL),
    ('TSN-2', 'COOLING', NULL, 'ONAF'),
    ('TSN-2', 'R', 6, NULL),
    ('TSN-2', 'DELTA_THETA_OR', 45, NULL),
    ('TSN-2', 'H_GR', 26, NULL),
    ('TSN-2', 'X', 0.8, NULL),
    ('TSN-2', 'Y', 1.3, NULL),
    ('TSN-2', 'K11', 0.5, NULL),
    ('TSN-2', 'K21', 2.0, NULL),
    ('TSN-2', 'K22', 2.0, NULL),
    ('TSN-2', 'TAU_O', 150, NULL),
    ('TSN-2', 'TAU_W', 7, NULL),
    ('TSN-2', 'DT_MIN', 1, NULL),
    ('TSN-2', 'REFERENCE_LIFE_H', 180000, NULL),
    ('TSN-2', 'INITIAL_WEAR_MIN', 5400000, NULL)
) AS v(eq, param, num, txt)
JOIN equipment e ON e.code = v.eq
JOIN parameter p ON p.code = v.param
JOIN equipment_parameter ep ON ep.equipment_id = e.id AND ep.parameter_id = p.id;

-- ---------------------------------------------------------------------
-- OPC UA connection and channels (signal address = OPC UA NodeId)
-- ---------------------------------------------------------------------
INSERT INTO asutp_connection (name, protocol, address, poll_period_s, is_active) VALUES
    ('Эмулятор АСУ ТП (OPC UA)', 'OPC_UA', 'opc.tcp://asutp-emulator:4840/', 1, true);

-- max_delay_s = 9 s so that a communication loss is reported not later than 10 s (spec 5.1, comm_loss);
-- the Event variable changes only on events, so its delay is one day.
INSERT INTO channel (connection_id, equipment_parameter_id, signal_address, scale, offset_value, max_delay_s)
SELECT c.id, ep.id, 'ns=2;s=Electroshop/' || e.code || '/' || v.var, 1, 0,
       CASE WHEN v.var = 'Event' THEN 86400 ELSE 9 END
FROM asutp_connection c
CROSS JOIN equipment e
CROSS JOIN (VALUES ('I_HV', 'I_HV'), ('U_LV', 'U_LV'), ('TapPos', 'TAP_POS'), ('TopOil', 'TOP_OIL'),
                   ('Ambient', 'AMBIENT'), ('FansOn', 'FANS_ON'), ('Event', 'EVENT')) AS v(var, param)
JOIN parameter p ON p.code = v.param
JOIN equipment_parameter ep ON ep.equipment_id = e.id AND ep.parameter_id = p.id
WHERE c.address = 'opc.tcp://asutp-emulator:4840/' AND e.code IN ('TSN-1', 'TSN-2')
ORDER BY e.code, v.var;

-- ---------------------------------------------------------------------
-- Invalidity reasons, event types
-- ---------------------------------------------------------------------
INSERT INTO invalid_reason (code, name) VALUES
    ('RANGE',                   'Выход за допустимый диапазон'),
    ('RATE',                    'Недопустимая скорость изменения'),
    ('STUCK',                   'Залипание (значение не меняется)'),
    ('INCONSISTENT',            'Несогласованность с другими параметрами'),
    ('OPC_STATUS',              'Признак качества АСУ ТП не Good'),
    ('NO_VALID_DATA',           'Нет достоверных значений за интервал'),
    ('TEST_CONDITIONS',         'Условия испытаний не соответствуют нормам'),
    ('INSTRUMENT_VERIFICATION', 'Просрочена поверка средства измерений'),
    ('UNIT_RANGE',              'Значение вне допустимого диапазона единиц измерения');

INSERT INTO event_type (code, name) VALUES
    ('SHORT_CIRCUIT', 'Сквозное короткое замыкание'),
    ('OTHER',         'Прочее событие АСУ ТП');

-- ---------------------------------------------------------------------
-- Validity rules (processing-service). Rate is per model minute; stuck_hours in model hours.
-- Ranges for test parameters are the admissible ranges of units (checked for protocols).
-- ---------------------------------------------------------------------
INSERT INTO validity_rule (type_id, parameter_id, min_value, max_value, max_rate_per_min, stuck_hours, regulation_id, clause)
SELECT t.id, p.id, v.min_v, v.max_v, v.rate, v.stuck, r.id, v.clause
FROM (VALUES
    ('I_HV',            0::numeric, 25000::numeric, NULL::numeric, NULL::numeric, 'РБ-136-17', 'прил. 3'),
    ('U_LV',            0,     13,     NULL, NULL, 'РБ-136-17', 'прил. 3'),
    ('TAP_POS',         1,     19,     NULL, NULL, 'РБ-136-17', 'прил. 3'),
    ('TOP_OIL',         -45,   130,    5,    0.5,  'РБ-136-17', 'прил. 3'),
    ('AMBIENT',         -50,   50,     5,    NULL, 'РБ-136-17', 'прил. 3'),
    ('FANS_ON',         0,     1,      NULL, NULL, 'РБ-136-17', 'прил. 3'),
    ('INSULATION_R',    0,     1000000, NULL, NULL, 'СТО 34.01-23.1-001-2026', '5.2'),
    ('TG_DELTA',        0,     100,    NULL, NULL, 'СТО 34.01-23.1-001-2026', '5.2'),
    ('OIL_BREAKDOWN_V', 0,     120,    NULL, NULL, 'СТО 34.01-23.1-001-2026', '5.2'),
    ('OIL_MOISTURE',    0,     1000,   NULL, NULL, 'СТО 34.01-23.1-001-2026', '5.2')
) AS v(param, min_v, max_v, rate, stuck, reg, clause)
JOIN equipment_type t ON t.code = 'TSN'
JOIN parameter p ON p.code = v.param
LEFT JOIN regulations r ON r.code = v.reg;

-- ---------------------------------------------------------------------
-- Methods
-- ---------------------------------------------------------------------
INSERT INTO method (code, name, regulation_id, clause, version)
SELECT v.code, v.name, r.id, v.clause, v.version
FROM (VALUES
    ('IEC60076_7_DIFF', 'Тепловая модель МЭК 60076-7 (разностные уравнения), скорость старения и износ изоляции', 'IEC 60076-7:2018', '8.2.3, 6.3', '1.0'),
    ('ML_TOPOIL',       'ML-модель температуры верхних слоёв масла (обнаружение нарушений охлаждения)', NULL, NULL, '1.0')
) AS v(code, name, reg, clause, version)
LEFT JOIN regulations r ON r.code = v.reg;

INSERT INTO type_method (type_id, method_id, is_active)
SELECT t.id, m.id, true FROM equipment_type t CROSS JOIN method m WHERE t.code = 'TSN';

-- ---------------------------------------------------------------------
-- Warning rules (diagnostics-service). hold_hours by level: 1 - 48 h, 2 - 24 h, 3 - 12 h, 4 - 6 h;
-- full reset after reset_hours = 24 h without triggering.
-- ML_EXCEED_HOURS rows are the thresholds of the ML residual level (spec 6.2), read by ml-twin:
-- level N when the number of hours with |E| > FIT among the last 6 is >= threshold.
-- ---------------------------------------------------------------------
INSERT INTO rule (type_id, parameter_id, level, comparison, threshold, hold_hours, reset_hours, regulation_id, clause)
SELECT t.id, p.id, v.lvl, v.cmp, v.thr, v.hold, 24, r.id, v.clause
FROM (VALUES
    ('THETA_H',            1::smallint, '>=', 110::numeric, 48::numeric, 'IEC 60076-7:2018', '7.3, табл. 3'),
    ('THETA_H',            2, '>=', 113, 24, 'IEC 60076-7:2018', '7.3, табл. 3'),
    ('THETA_H',            3, '>=', 116, 12, 'IEC 60076-7:2018', '7.3, табл. 3'),
    ('THETA_H',            4, '>=', 120, 6,  'IEC 60076-7:2018', '7.3, табл. 3'),
    ('TOP_OIL',            1, '>=', 95,  48, 'IEC 60076-7:2018', '7.3, табл. 3'),
    ('TOP_OIL',            2, '>=', 98,  24, 'IEC 60076-7:2018', '7.3, табл. 3'),
    ('TOP_OIL',            3, '>=', 101, 12, 'IEC 60076-7:2018', '7.3, табл. 3'),
    ('TOP_OIL',            4, '>=', 105, 6,  'IEC 60076-7:2018', '7.3, табл. 3'),
    ('ML_RESIDUAL_LEVEL',  1, '>=', 1,   48, 'РБ-136-17', NULL),
    ('ML_RESIDUAL_LEVEL',  2, '>=', 2,   24, 'РБ-136-17', NULL),
    ('ML_RESIDUAL_LEVEL',  3, '>=', 3,   12, 'РБ-136-17', NULL),
    ('ML_RESIDUAL_LEVEL',  4, '>=', 4,   6,  'РБ-136-17', NULL),
    ('ML_EXCEED_HOURS',    1, '>=', 1,   48, NULL, NULL),
    ('ML_EXCEED_HOURS',    2, '>=', 2,   24, NULL, NULL),
    ('ML_EXCEED_HOURS',    3, '>=', 4,   12, NULL, NULL),
    ('ML_EXCEED_HOURS',    4, '>=', 6,   6,  NULL, NULL),
    ('REMAINING_LIFE_PCT', 2, '<=', 10,  24, 'IEC 60076-7:2018', '6.3')
) AS v(param, lvl, cmp, thr, hold, reg, clause)
JOIN equipment_type t ON t.code = 'TSN'
JOIN parameter p ON p.code = v.param
LEFT JOIN regulations r ON r.code = v.reg;

-- ---------------------------------------------------------------------
-- Tests: instruments, test types, conditions, norms, schedule
-- ---------------------------------------------------------------------
INSERT INTO instrument (name, serial_no, verified_until) VALUES
    ('Мегаомметр MIC-2510',                    'MIC2510-04417', DATE '2027-09-30'),
    ('Измеритель параметров изоляции Тангенс-2000', 'TG2000-1182', DATE '2027-06-30'),
    ('Аппарат испытания масла АИМ-90',         'AIM90-3321',    DATE '2027-05-31'),
    ('Мегаомметр ЭС0202/2-Г (поверка просрочена)', 'ES0202-7710', DATE '2025-12-31');

INSERT INTO test_type (code, name, laboratory, requires_sample, regulation_id, clause)
SELECT v.code, v.name, v.lab, v.sample, r.id, v.clause
FROM (VALUES
    ('INSULATION_RESISTANCE', 'Измерение сопротивления изоляции обмоток', 'electrical', false, '5.2'),
    ('TG_DELTA',              'Измерение тангенса угла диэлектрических потерь изоляции обмоток', 'electrical', false, '5.2'),
    ('OIL_ANALYSIS',          'Сокращённый анализ трансформаторного масла', 'chemical', true, '5.2')
) AS v(code, name, lab, sample, clause)
JOIN regulations r ON r.code = 'СТО 34.01-23.1-001-2026';

INSERT INTO test_type_parameter (test_type_id, parameter_id)
SELECT tt.id, p.id
FROM (VALUES
    ('INSULATION_RESISTANCE', 'INSULATION_R'), ('INSULATION_RESISTANCE', 'INSULATION_TEMP'), ('INSULATION_RESISTANCE', 'AIR_HUMIDITY'),
    ('TG_DELTA', 'TG_DELTA'), ('TG_DELTA', 'INSULATION_TEMP'), ('TG_DELTA', 'AIR_HUMIDITY'),
    ('OIL_ANALYSIS', 'OIL_BREAKDOWN_V'), ('OIL_ANALYSIS', 'OIL_MOISTURE'), ('OIL_ANALYSIS', 'AIR_HUMIDITY')
) AS v(tt, param)
JOIN test_type tt ON tt.code = v.tt
JOIN parameter p ON p.code = v.param;

-- Conditions: insulation temperature not below +5 degC, relative humidity not above 70 % (СТО, п. 5.2)
INSERT INTO test_condition (test_type_id, parameter_id, min_value, max_value, regulation_id, clause)
SELECT tt.id, p.id, v.min_v, v.max_v, r.id, '5.2'
FROM (VALUES
    ('INSULATION_RESISTANCE', 'INSULATION_TEMP', 5::numeric, NULL::numeric),
    ('INSULATION_RESISTANCE', 'AIR_HUMIDITY', NULL, 70),
    ('TG_DELTA', 'INSULATION_TEMP', 5, NULL),
    ('TG_DELTA', 'AIR_HUMIDITY', NULL, 70),
    ('OIL_ANALYSIS', 'AIR_HUMIDITY', NULL, 70)
) AS v(tt, param, min_v, max_v)
JOIN test_type tt ON tt.code = v.tt
JOIN parameter p ON p.code = v.param
JOIN regulations r ON r.code = 'СТО 34.01-23.1-001-2026';

-- Norms of results for TSN (informative, a value out of norm does not block approval)
INSERT INTO test_norm (test_type_id, type_id, parameter_id, min_value, max_value, regulation_id, clause)
SELECT tt.id, t.id, p.id, v.min_v, v.max_v, r.id, '5.2'
FROM (VALUES
    ('INSULATION_RESISTANCE', 'INSULATION_R', 300::numeric, NULL::numeric),
    ('TG_DELTA', 'TG_DELTA', NULL, 1.0),
    ('OIL_ANALYSIS', 'OIL_BREAKDOWN_V', 45, NULL),
    ('OIL_ANALYSIS', 'OIL_MOISTURE', NULL, 20)
) AS v(tt, param, min_v, max_v)
JOIN test_type tt ON tt.code = v.tt
JOIN equipment_type t ON t.code = 'TSN'
JOIN parameter p ON p.code = v.param
JOIN regulations r ON r.code = 'СТО 34.01-23.1-001-2026';

-- Schedule: TSN-1 insulation test due in 7 days, TSN-2 insulation test already overdue
INSERT INTO equipment_test_type (equipment_id, test_type_id, period_months, last_date, next_date, status)
SELECT e.id, tt.id, v.period,
       (CURRENT_DATE + v.next_in_days - make_interval(months => v.period))::date,
       CURRENT_DATE + v.next_in_days,
       CASE WHEN v.next_in_days < 0 THEN 'overdue' WHEN v.next_in_days <= 14 THEN 'due' ELSE 'planned' END
FROM (VALUES
    ('TSN-1', 'INSULATION_RESISTANCE', 12, 7),
    ('TSN-2', 'INSULATION_RESISTANCE', 12, -5),
    ('TSN-1', 'TG_DELTA',              24, 120),
    ('TSN-2', 'TG_DELTA',              24, 200),
    ('TSN-1', 'OIL_ANALYSIS',          6,  60),
    ('TSN-2', 'OIL_ANALYSIS',          6,  45)
) AS v(eq, tt, period, next_in_days)
JOIN equipment e ON e.code = v.eq
JOIN test_type tt ON tt.code = v.tt;
