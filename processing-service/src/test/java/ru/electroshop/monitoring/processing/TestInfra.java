package ru.electroshop.monitoring.processing;

import org.flywaydb.core.Flyway;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.function.BooleanSupplier;

/** TimescaleDB + Kafka containers shared by the integration tests; the schema is migrated with db/migration. */
final class TestInfra {
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:latest-pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("monitoring").withUsername("monitoring").withPassword("monitoring");
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.1"));

    private static boolean started;

    private TestInfra() {
    }

    static synchronized void start() {
        if (started) {
            return;
        }
        POSTGRES.start();
        KAFKA.start();
        String url = baseUrl();
        try (Connection c = DriverManager.getConnection(url, "monitoring", "monitoring");
             Statement s = c.createStatement()) {
            // same as db/init: TimescaleDB is created in schema monitoring by the Flyway callback after V1
            s.execute("DROP EXTENSION IF EXISTS timescaledb");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        Flyway.configure().dataSource(url, "monitoring", "monitoring").schemas("public")
                .locations("filesystem:../db/migration", "filesystem:../db/callbacks").load().migrate();
        started = true;
    }

    static String baseUrl() {
        return "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/monitoring";
    }

    static String jdbcUrl() {
        return baseUrl() + "?currentSchema=monitoring";
    }

    static void await(String what, long timeoutMs, BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(200);
        }
        throw new AssertionError("Timeout waiting for " + what);
    }
}
