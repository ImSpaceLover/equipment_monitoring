-- =====================================================================
--  Миграция V2: гипертаблицы TimescaleDB для временных рядов
--  Выполняется после monitoring_schema.sql в образе timescale/timescaledb.
--  Первичные ключи measurement (channel_id, ts) и calc_value
--  (equipment_parameter_id, method_id, ts) уже содержат столбец времени,
--  как того требует TimescaleDB.
-- =====================================================================
CREATE EXTENSION IF NOT EXISTS timescaledb;
SET search_path TO monitoring;

SELECT create_hypertable('monitoring.measurement', by_range('ts', INTERVAL '1 day'));
SELECT create_hypertable('monitoring.calc_value',  by_range('ts', INTERVAL '7 days'));

-- Сжатие данных старше 30 дней
ALTER TABLE measurement SET (timescaledb.compress, timescaledb.compress_segmentby = 'channel_id');
SELECT add_compression_policy('monitoring.measurement', INTERVAL '30 days');

-- Хранение оперативных данных не менее 1 года (нефункциональное требование)
SELECT add_retention_policy('monitoring.measurement', INTERVAL '400 days');
