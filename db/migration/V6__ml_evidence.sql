-- =====================================================================
--  Migration V6: hourly evidence of the ML twin (Cobalt spec ENG-02, DATA-04; docs/DECISIONS.md item 61).
--  ml_evidence keeps what ml-twin published for a model hour: measured and predicted
--  oil temperature, E, FIT, level and the producer's own window evidence (number of
--  hours with |E| > FIT, number of observations, continuity of the window).
--  Key (equipment, model-hour start, model version): a Kafka replay adds no row.
--  warning.evidence_hour / evidence_model_version link an ML warning to the result
--  that raised or escalated it. Forward-only: V1-V5 stay unchanged; older hours have
--  no evidence rows (only calc_value ML_PREDICTED / ML_RESIDUAL_LEVEL).
-- =====================================================================
SET search_path TO monitoring;

CREATE TABLE ml_evidence (
    equipment_id      int         NOT NULL REFERENCES equipment(id),
    hour_start        timestamptz NOT NULL,
    model_version     varchar(20) NOT NULL,
    measured          numeric,
    predicted         numeric,
    e                 numeric,
    fit               numeric,
    level             smallint    CHECK (level BETWEEN 0 AND 4),
    exceed_count      smallint    CHECK (exceed_count >= 0),
    window_size       smallint    CHECK (window_size >= 0),
    window_continuous boolean,
    ingested_at       timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (equipment_id, hour_start, model_version),
    CHECK (exceed_count IS NULL OR window_size IS NULL OR exceed_count <= window_size)
);
COMMENT ON TABLE ml_evidence IS 'Почасовые результаты ML-модели, опубликованные ml-twin (основание уровня расхождения)';
COMMENT ON COLUMN ml_evidence.hour_start IS 'Начало модельного часа (метка результата ML)';
COMMENT ON COLUMN ml_evidence.model_version IS 'Версия ML-модели, выдавшей результат';
COMMENT ON COLUMN ml_evidence.measured IS 'Среднее достоверных измерений температуры масла за час, °C';
COMMENT ON COLUMN ml_evidence.predicted IS 'Прогноз температуры масла, °C';
COMMENT ON COLUMN ml_evidence.e IS 'Отклонение E = измерение - прогноз, °C (со знаком)';
COMMENT ON COLUMN ml_evidence.fit IS 'Порог FIT модели, действовавший для этого часа, °C';
COMMENT ON COLUMN ml_evidence.level IS 'Уровень расхождения 0-4, вычисленный ml-twin';
COMMENT ON COLUMN ml_evidence.exceed_count IS 'Число наблюдений окна с |E| > FIT (NULL - старый формат сообщения, неизвестно)';
COMMENT ON COLUMN ml_evidence.window_size IS 'Число почасовых наблюдений в окне (не более 6; NULL - неизвестно)';
COMMENT ON COLUMN ml_evidence.window_continuous IS 'Окно состоит из 6 подряд идущих модельных часов (NULL - неизвестно)';
COMMENT ON COLUMN ml_evidence.ingested_at IS 'Время записи результата в БД (реальное время)';

CREATE INDEX ix_ml_evidence_equipment_hour ON ml_evidence (equipment_id, hour_start);

ALTER TABLE warning ADD COLUMN evidence_hour timestamptz;
ALTER TABLE warning ADD COLUMN evidence_model_version varchar(20);
COMMENT ON COLUMN warning.evidence_hour IS 'Модельный час результата ML, по которому предупреждение создано или повышено';
COMMENT ON COLUMN warning.evidence_model_version IS 'Версия ML-модели этого результата (ключ ml_evidence вместе с evidence_hour)';

-- open warnings of a unit (monitor counts and the context list)
CREATE INDEX ix_warning_open_equipment ON warning (equipment_id, level DESC, raised_at DESC, id)
    WHERE status IN ('active', 'acknowledged');

-- effective-dated passport lookup (rated current of K at each minute, rated power at the watermark)
CREATE INDEX ix_parameter_value_ep_from ON parameter_value (equipment_parameter_id, valid_from);
