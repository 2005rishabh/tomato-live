package com.tomato.common;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

class RiderOfferHistorySchemaTest {

    private static final Pattern UNCONDITIONAL_UNIQUE_ORDER_RIDER = Pattern.compile(
            "UNIQUE\\s*\\(\\s*order_id\\s*,\\s*rider_id\\s*\\)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern NON_PARTIAL_UNIQUE_INDEX_ON_RIDER_OFFERS = Pattern.compile(
            "CREATE\\s+UNIQUE\\s+INDEX\\b[^;]*\\bON\\s+rider_offers\\s*\\(\\s*order_id\\s*,\\s*rider_id\\s*\\)\\s*;",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );

    @Test
    void noMigrationAddsUnconditionalUniqueOrderRiderConstraint() throws Exception {
        Resource[] migrations = new PathMatchingResourcePatternResolver()
                .getResources("classpath*:db/migration/V*.sql");
        assertThat(migrations).isNotEmpty();

        for (Resource migration : migrations) {
            String rawSql = migration.getContentAsString(StandardCharsets.UTF_8);
            String sqlWithoutLineComments = rawSql.replaceAll("(?m)--.*$", "");

            assertThat(UNCONDITIONAL_UNIQUE_ORDER_RIDER.matcher(sqlWithoutLineComments).find())
                    .as("Migration %s must not define UNIQUE(order_id, rider_id)", migration.getFilename())
                    .isFalse();
            assertThat(NON_PARTIAL_UNIQUE_INDEX_ON_RIDER_OFFERS.matcher(sqlWithoutLineComments).find())
                    .as("Migration %s must not define a non-partial unique index on rider_offers(order_id, rider_id)",
                            migration.getFilename())
                    .isFalse();
        }
    }

    @Nested
    @Testcontainers(disabledWithoutDocker = true)
    class PostgresCatalogIntegration {

        @Container
        static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

        @Test
        void riderOffersCatalogHasOnlyPartialUniqueIndex() throws SQLException {
            Flyway.configure()
                    .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();

            try (Connection conn = DriverManager.getConnection(
                    POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                 Statement stmt = conn.createStatement()) {

                // No UNIQUE constraint (contype = 'u') on rider_offers.
                try (ResultSet rs = stmt.executeQuery(
                        "SELECT conname FROM pg_constraint "
                                + "WHERE conrelid = 'rider_offers'::regclass AND contype = 'u'")) {
                    assertThat(rs.next()).isFalse();
                }

                // Every non-PK unique index on rider_offers must be partial (have a WHERE predicate).
                List<String> nonPartialUniqueIndexes = new ArrayList<>();
                List<String> partialUniqueIndexDefs = new ArrayList<>();
                try (ResultSet rs = stmt.executeQuery(
                        "SELECT ic.relname, i.indpred IS NOT NULL AS is_partial, pg_get_indexdef(i.indexrelid) AS def "
                                + "FROM pg_index i "
                                + "JOIN pg_class ic ON ic.oid = i.indexrelid "
                                + "WHERE i.indrelid = 'rider_offers'::regclass "
                                + "AND i.indisunique AND NOT i.indisprimary")) {
                    while (rs.next()) {
                        if (rs.getBoolean("is_partial")) {
                            partialUniqueIndexDefs.add(rs.getString("def").toUpperCase(Locale.ROOT));
                        } else {
                            nonPartialUniqueIndexes.add(rs.getString("relname"));
                        }
                    }
                }

                assertThat(nonPartialUniqueIndexes).isEmpty();
                assertThat(partialUniqueIndexDefs).anyMatch(def ->
                        def.contains("(ORDER_ID, RIDER_ID)") && def.contains("WHERE"));
            }
        }
    }
}
