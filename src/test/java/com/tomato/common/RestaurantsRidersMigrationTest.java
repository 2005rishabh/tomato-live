package com.tomato.common;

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

class RestaurantsRidersMigrationTest {

    @Test
    void v2MigrationResourceExists() {
        assertThat(new ClassPathResource("db/migration/V2__create_restaurants_and_riders.sql").exists()).isTrue();
    }

    @Nested
    @Testcontainers(disabledWithoutDocker = true)
    class PostgresIntegration {

        @Container
        static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

        @Test
        void v2MigrationEnforcesCoordinateAndCapacityConstraints() throws SQLException {
            Flyway.configure()
                    .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();

            try (Connection conn = DriverManager.getConnection(
                    POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
                UUID restUserId = insertUser(conn, "rest@example.com", "RESTAURANT");
                UUID riderUserId = insertUser(conn, "rider@example.com", "RIDER");

                try (PreparedStatement stmt = conn.prepareStatement(
                        "INSERT INTO restaurants (id, user_id, name, latitude, longitude) VALUES (?, ?, ?, ?, ?)")) {
                    stmt.setObject(1, UUID.randomUUID());
                    stmt.setObject(2, restUserId);
                    stmt.setString(3, "Tomato Kitchen");
                    stmt.setDouble(4, 28.4595);
                    stmt.setDouble(5, 77.0266);
                    assertThat(stmt.executeUpdate()).isEqualTo(1);
                }

                // Invalid latitude must fail check constraint.
                UUID badRestUserId = insertUser(conn, "badrest@example.com", "RESTAURANT");
                try (PreparedStatement stmt = conn.prepareStatement(
                        "INSERT INTO restaurants (id, user_id, name, latitude, longitude) VALUES (?, ?, ?, ?, ?)")) {
                    stmt.setObject(1, UUID.randomUUID());
                    stmt.setObject(2, badRestUserId);
                    stmt.setString(3, "Bad Kitchen");
                    stmt.setDouble(4, 95.0);
                    stmt.setDouble(5, 77.0);
                    assertThatThrownBy(stmt::executeUpdate).isInstanceOf(SQLException.class);
                }

                UUID riderId = UUID.randomUUID();
                try (PreparedStatement stmt = conn.prepareStatement(
                        "INSERT INTO riders (id, user_id, capacity, active_orders) VALUES (?, ?, ?, ?)")) {
                    stmt.setObject(1, riderId);
                    stmt.setObject(2, riderUserId);
                    stmt.setInt(3, 2);
                    stmt.setInt(4, 2);
                    assertThat(stmt.executeUpdate()).isEqualTo(1);
                }

                // active_orders > capacity must fail check constraint.
                try (PreparedStatement stmt = conn.prepareStatement(
                        "UPDATE riders SET active_orders = 3 WHERE id = ?")) {
                    stmt.setObject(1, riderId);
                    assertThatThrownBy(stmt::executeUpdate).isInstanceOf(SQLException.class);
                }
            }
        }

        private UUID insertUser(Connection conn, String email, String role) throws SQLException {
            UUID userId = UUID.randomUUID();
            try (PreparedStatement stmt = conn.prepareStatement(
                    "INSERT INTO users (id, email, password_hash, role) VALUES (?, ?, ?, ?)")) {
                stmt.setObject(1, userId);
                stmt.setString(2, email);
                stmt.setString(3, "$2a$10$hash");
                stmt.setString(4, role);
                stmt.executeUpdate();
            }
            return userId;
        }
    }
}
