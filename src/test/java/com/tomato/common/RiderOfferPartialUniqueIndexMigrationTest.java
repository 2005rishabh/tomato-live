package com.tomato.common;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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

class RiderOfferPartialUniqueIndexMigrationTest {

    @Test
    void v5MigrationDefinesPartialUniqueIndexOnOrderAndRiderWhenPending() throws Exception {
        ClassPathResource resource =
                new ClassPathResource("db/migration/V5__add_rider_offers_pending_unique_index.sql");
        assertThat(resource.exists()).isTrue();
        String sql = resource.getContentAsString(StandardCharsets.UTF_8);

        assertThat(sql).contains(
                "CREATE UNIQUE INDEX uq_rider_offers_pending_order_rider",
                "ON rider_offers (order_id, rider_id)",
                "WHERE status = 'PENDING'"
        );
    }

    @Nested
    @Testcontainers(disabledWithoutDocker = true)
    class PostgresIntegration {

        @Container
        static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

        @Test
        void partialUniqueIndexBlocksDuplicatePendingButAllowsReofferAfterExpiry() throws SQLException {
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
                UUID riderUser = insertUser(conn, "rider@example.com", "RIDER");
                UUID riderId = insertRider(conn, riderUser);
                UUID orderId = insertOrder(conn, customerId, restaurantId);

                UUID firstOfferId = insertOffer(conn, orderId, riderId, "PENDING", 1);

                // Second simultaneous PENDING offer for same (order_id, rider_id) must fail.
                assertThatThrownBy(() -> insertOffer(conn, orderId, riderId, "PENDING", 2))
                        .isInstanceOf(SQLException.class);

                // Expire first offer, then re-offering same rider in a new round must succeed.
                try (PreparedStatement expire = conn.prepareStatement(
                        "UPDATE rider_offers SET status = 'EXPIRED' WHERE id = ?")) {
                    expire.setObject(1, firstOfferId);
                    assertThat(expire.executeUpdate()).isEqualTo(1);
                }

                insertOffer(conn, orderId, riderId, "PENDING", 2);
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

        private UUID insertRider(Connection conn, UUID userId) throws SQLException {
            UUID id = UUID.randomUUID();
            try (PreparedStatement s = conn.prepareStatement(
                    "INSERT INTO riders (id, user_id, capacity, active_orders) VALUES (?, ?, 2, 0)")) {
                s.setObject(1, id);
                s.setObject(2, userId);
                s.executeUpdate();
            }
            return id;
        }

        private UUID insertOrder(Connection conn, UUID customerId, UUID restaurantId) throws SQLException {
            UUID id = UUID.randomUUID();
            try (PreparedStatement s = conn.prepareStatement(
                    "INSERT INTO orders (id, customer_id, restaurant_id, status, payment_status, "
                            + "subtotal, delivery_fee, total) "
                            + "VALUES (?, ?, ?, 'READY', 'PAID', 300.00, 50.00, 350.00)")) {
                s.setObject(1, id);
                s.setObject(2, customerId);
                s.setObject(3, restaurantId);
                s.executeUpdate();
            }
            return id;
        }

        private UUID insertOffer(Connection conn, UUID orderId, UUID riderId, String status, int round)
                throws SQLException {
            UUID id = UUID.randomUUID();
            try (PreparedStatement s = conn.prepareStatement(
                    "INSERT INTO rider_offers (id, order_id, rider_id, status, expires_at, round_number) "
                            + "VALUES (?, ?, ?, ?, ?, ?)")) {
                s.setObject(1, id);
                s.setObject(2, orderId);
                s.setObject(3, riderId);
                s.setString(4, status);
                s.setTimestamp(5, Timestamp.from(Instant.now().plus(30, ChronoUnit.SECONDS)));
                s.setInt(6, round);
                s.executeUpdate();
            }
            return id;
        }
    }
}
