-- PostgreSQL init script (runs once, when the data volume is created).
-- The timescale/timescaledb image pre-installs the extension into schema "public", but
-- V2__timescale.sql (used unchanged) sets search_path to "monitoring" and calls TimescaleDB
-- functions without a schema. The extension is therefore removed here and created inside the
-- "monitoring" schema by the Flyway callback db/callbacks/beforeEachMigrate.sql right after V1.
DROP EXTENSION IF EXISTS timescaledb;
