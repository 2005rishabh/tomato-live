package com.tomato.common;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

class CoreDomainMigrationTest {

    @Test
    void v3MigrationDefinesAllCoreTablesWithoutRiderOfferHistoryUniqueConstraint() throws Exception {
        ClassPathResource resource = new ClassPathResource("db/migration/V3__create_core_domain_tables.sql");
        assertThat(resource.exists()).isTrue();
        String sql = resource.getContentAsString(StandardCharsets.UTF_8);

        assertThat(sql).contains(
                "CREATE TABLE orders",
                "CREATE TABLE order_events",
                "CREATE TABLE payments",
                "CREATE TABLE webhook_events",
                "CREATE TABLE idempotency_keys",
                "CREATE TABLE rider_offers",
                "CREATE TABLE dispatch_attempts",
                "CREATE TABLE outbox_events",
                "CREATE TABLE order_delay_assessments"
        );
        assertThat(sql.toUpperCase()).doesNotContain("UNIQUE (ORDER_ID, RIDER_ID)");
        assertThat(sql.toUpperCase()).doesNotContain("UNIQUE(ORDER_ID, RIDER_ID)");
    }

    @Nested
    @Testcontainers(disabledWithoutDocker = true)
    class PostgresIntegration {

        @Container
        static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

        @Test
        void v3MigrationCreatesAllExpectedTables() throws SQLException {
            Flyway.configure()
                    .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();

            Set<String> tables = new HashSet<>();
            try (Connection conn = DriverManager.getConnection(
                    POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                 Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery(
                         "SELECT tablename FROM pg_tables WHERE schemaname = 'public'")) {
                while (rs.next()) {
                    tables.add(rs.getString("tablename"));
                }
            }

            assertThat(tables).contains(
                    "orders",
                    "order_events",
                    "payments",
                    "webhook_events",
                    "idempotency_keys",
                    "rider_offers",
                    "dispatch_attempts",
                    "outbox_events",
                    "order_delay_assessments"
            );
        }
    }
}
