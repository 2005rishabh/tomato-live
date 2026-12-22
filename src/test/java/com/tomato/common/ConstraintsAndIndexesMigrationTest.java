package com.tomato.common;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConstraintsAndIndexesMigrationTest {

    @Test
    void v4MigrationDefinesRequiredConstraintsAndIndexes() throws Exception {
        ClassPathResource resource = new ClassPathResource("db/migration/V4__add_constraints_and_indexes.sql");
        assertThat(resource.exists()).isTrue();
        String sql = resource.getContentAsString(StandardCharsets.UTF_8);

        assertThat(sql).contains(
                "fk_orders_customer",
                "fk_orders_restaurant",
                "fk_orders_rider",
                "fk_idempotency_keys_order",
                "DEFERRABLE INITIALLY DEFERRED",
                "ck_orders_status",
                "ck_orders_payment_status",
                "ck_orders_amounts",
                "ck_outbox_events_status",
                "ck_order_delay_assessments_reason",
                "uq_idempotency_customer_key",
                "uq_webhook_provider_event",
                "ix_outbox_pending_available",
                "ix_outbox_processing_lease",
                "ix_orders_customer_created",
                "ix_orders_restaurant_status",
                "ix_offers_rider_status_expiry",
                "ix_order_events_order_created"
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
        void v4MigrationEnforcesUniqueIndexesAndCheckConstraints() throws SQLException {
            Flyway.configure()
                    .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();

            try (Connection conn = DriverManager.getConnection(
                    POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
                // Duplicate webhook event ID must fail unique index.
                try (PreparedStatement stmt = conn.prepareStatement(
                        "INSERT INTO webhook_events (id, provider_event_id, event_type) VALUES (?, ?, ?)")) {
                    stmt.setObject(1, UUID.randomUUID());
                    stmt.setString(2, "evt_dup_1");
                    stmt.setString(3, "payment.succeeded");
                    assertThat(stmt.executeUpdate()).isEqualTo(1);

                    stmt.setObject(1, UUID.randomUUID());
                    assertThatThrownBy(stmt::executeUpdate).isInstanceOf(SQLException.class);
                }

                // Invalid outbox status must fail check constraint.
                try (PreparedStatement stmt = conn.prepareStatement(
                        "INSERT INTO outbox_events (id, event_type, aggregate_id, payload, status) "
                                + "VALUES (?, ?, ?, '{}'::jsonb, ?)")) {
                    stmt.setObject(1, UUID.randomUUID());
                    stmt.setString(2, "ORDER_READY");
                    stmt.setObject(3, UUID.randomUUID());
                    stmt.setString(4, "BOGUS");
                    assertThatThrownBy(stmt::executeUpdate).isInstanceOf(SQLException.class);
                }
            }
        }
    }
}
