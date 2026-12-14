-- Flyway callback (runs before every migration). See db/init/010_timescaledb_in_monitoring.sql:
-- once V1 has created the "monitoring" schema, TimescaleDB is created inside it so that
-- V2__timescale.sql (used unchanged) resolves create_hypertable / by_range with search_path = monitoring.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'monitoring')
       AND NOT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'timescaledb') THEN
        CREATE EXTENSION timescaledb SCHEMA monitoring;
    END IF;
END
$$;
