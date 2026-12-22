package com.tomato.order.repository;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

class IdempotencyKeyRepositoryTest {

    @Test
    void claimSqlUsesAtomicInsertOnConflictDoNothingReturningId() {
        String normalized = IdempotencyKeyRepository.CLAIM_SQL.replaceAll("\\s+", " ").trim().toUpperCase();

        assertThat(normalized).startsWith("INSERT INTO IDEMPOTENCY_KEYS");
        assertThat(normalized).contains("ON CONFLICT (CUSTOMER_ID, IDEMPOTENCY_KEY) DO NOTHING");
        assertThat(normalized).contains("RETURNING ID");
    }

    @Nested
    @Testcontainers(disabledWithoutDocker = true)
    class PostgresIntegration {

        @Container
        static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

        @Test
        void claimReturnsIdOnceAndDefersOrderFkUntilCommit() throws SQLException {
            Flyway.configure()
                    .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();

            try (Connection conn = DriverManager.getConnection(
                    POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
                UUID custUser = insertUser(conn, "cust@example.com", "CUSTOMER");
                UUID customerId = insertCustomer(conn, custUser);
                UUID restUser = insertUser(conn, "rest@example.com", "RESTAURANT");
                UUID restaurantId = insertRestaurant(conn, restUser);
                UUID orderId = UUID.randomUUID();
                UUID firstClaimId = UUID.randomUUID();
                String hash = "a".repeat(64);
                Instant now = Instant.now();

                conn.setAutoCommit(false);
                assertThat(executeClaim(conn, firstClaimId, customerId, "idem-1", hash, orderId, now))
                        .isEqualTo(firstClaimId);
                // Inserting the order after the claim works inside the same transaction thanks to DEFERRABLE FK.
                insertOrder(conn, orderId, customerId, restaurantId);
                conn.commit();

                conn.setAutoCommit(true);
                // Re-claiming same (customer_id, idempotency_key) must return no row.
                assertThat(executeClaim(conn, UUID.randomUUID(), customerId, "idem-1", hash, UUID.randomUUID(), now))
                        .isNull();
            }
        }

        private UUID executeClaim(
                Connection conn,
                UUID id,
                UUID customerId,
                String key,
                String hash,
                UUID orderId,
                Instant createdAt
        ) throws SQLException {
            String jdbcSql = IdempotencyKeyRepository.CLAIM_SQL
                    .replace(":idempotencyKey", "?")
                    .replace(":customerId", "?")
                    .replace(":requestHash", "?")
                    .replace(":orderId", "?")
                    .replace(":createdAt", "?")
                    .replace(":id", "?");
            try (PreparedStatement stmt = conn.prepareStatement(jdbcSql)) {
                stmt.setObject(1, id);
                stmt.setObject(2, customerId);
                stmt.setString(3, key);
                stmt.setString(4, hash);
                stmt.setObject(5, orderId);
                stmt.setTimestamp(6, Timestamp.from(createdAt));
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? rs.getObject(1, UUID.class) : null;
                }
            }
        }

        private UUID insertUser(Connection conn, String email, String role) throws SQLException {
            UUID id = UUID.randomUUID();
            try (PreparedStatement s = conn.prepareStatement(
                    "INSERT INTO users (id, email, password_hash, role) VALUES (?, ?, '$2a$10$h', ?)")) {
                s.setObject(1, id);
                s.setString(2, email);
                s.setString(3, role);
                s.executeUpdate();
            }
            return id;
        }

        private UUID insertCustomer(Connection conn, UUID userId) throws SQLException {
            UUID id = UUID.randomUUID();
            try (PreparedStatement s = conn.prepareStatement(
                    "INSERT INTO customers (id, user_id, name) VALUES (?, ?, 'Cust')")) {
                s.setObject(1, id);
                s.setObject(2, userId);
                s.executeUpdate();
            }
            return id;
        }

        private UUID insertRestaurant(Connection conn, UUID userId) throws SQLException {
            UUID id = UUID.randomUUID();
            try (PreparedStatement s = conn.prepareStatement(
                    "INSERT INTO restaurants (id, user_id, name, latitude, longitude) "
                            + "VALUES (?, ?, 'Rest', 28.45, 77.02)")) {
                s.setObject(1, id);
                s.setObject(2, userId);
                s.executeUpdate();
            }
            return id;
        }

        private void insertOrder(Connection conn, UUID orderId, UUID customerId, UUID restaurantId)
                throws SQLException {
            try (PreparedStatement s = conn.prepareStatement(
                    "INSERT INTO orders (id, customer_id, restaurant_id, status, payment_status, "
                            + "subtotal, delivery_fee, total) "
                            + "VALUES (?, ?, ?, 'PLACED', 'PENDING', 300.00, 50.00, 350.00)")) {
                s.setObject(1, orderId);
                s.setObject(2, customerId);
                s.setObject(3, restaurantId);
                s.executeUpdate();
            }
        }
    }
}
