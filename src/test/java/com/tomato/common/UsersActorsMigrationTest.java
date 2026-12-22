package com.tomato.common;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class UsersActorsMigrationTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Test
    void v1MigrationResourceExists() {
        assertThat(new ClassPathResource("db/migration/V1__create_users_and_actors.sql").exists()).isTrue();
    }

    @Test
    void v1MigrationCreatesUsersAndCustomersWithConstraints() throws SQLException {
        Flyway flyway = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .load();
        flyway.migrate();

        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            UUID userId = UUID.randomUUID();
            UUID customerId = UUID.randomUUID();

            try (PreparedStatement insertUser = conn.prepareStatement(
                    "INSERT INTO users (id, email, password_hash, role) VALUES (?, ?, ?, ?)")) {
                insertUser.setObject(1, userId);
                insertUser.setString(2, "alice@example.com");
                insertUser.setString(3, "$2a$10$hash");
                insertUser.setString(4, "CUSTOMER");
                assertThat(insertUser.executeUpdate()).isEqualTo(1);
            }

            try (PreparedStatement insertCustomer = conn.prepareStatement(
                    "INSERT INTO customers (id, user_id, name) VALUES (?, ?, ?)")) {
                insertCustomer.setObject(1, customerId);
                insertCustomer.setObject(2, userId);
                insertCustomer.setString(3, "Alice");
                assertThat(insertCustomer.executeUpdate()).isEqualTo(1);
            }

            // Verify role check constraint rejects invalid roles.
            try (PreparedStatement badRole = conn.prepareStatement(
                    "INSERT INTO users (id, email, password_hash, role) VALUES (?, ?, ?, ?)")) {
                badRole.setObject(1, UUID.randomUUID());
                badRole.setString(2, "bob@example.com");
                badRole.setString(3, "$2a$10$hash");
                badRole.setString(4, "INVALID_ROLE");
                assertThatThrownBy(badRole::executeUpdate).isInstanceOf(SQLException.class);
            }

            // Verify email uniqueness constraint.
            try (PreparedStatement dupEmail = conn.prepareStatement(
                    "INSERT INTO users (id, email, password_hash, role) VALUES (?, ?, ?, ?)")) {
                dupEmail.setObject(1, UUID.randomUUID());
                dupEmail.setString(2, "alice@example.com");
                dupEmail.setString(3, "$2a$10$hash");
                dupEmail.setString(4, "CUSTOMER");
                assertThatThrownBy(dupEmail::executeUpdate).isInstanceOf(SQLException.class);
            }

            try (PreparedStatement query = conn.prepareStatement(
                    "SELECT u.role, c.name FROM users u JOIN customers c ON c.user_id = u.id WHERE u.id = ?")) {
                query.setObject(1, userId);
                try (ResultSet rs = query.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString("role")).isEqualTo("CUSTOMER");
                    assertThat(rs.getString("name")).isEqualTo("Alice");
                }
            }
        }
    }
}
