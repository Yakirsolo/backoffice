package com.backoffice.backend.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves V12 is safe for production data: every pre-existing row survives and lands in tenant #1.
 * Runs against an isolated schema in backoffice_test so cleaning it never touches real data.
 */
class V12MigrationTest {

    private static final String URL = System.getenv().getOrDefault("TEST_DB_URL", "jdbc:postgresql://localhost:5432/backoffice_test");
    private static final String USER = System.getenv().getOrDefault("DB_USERNAME", System.getProperty("user.name"));
    private static final String PASSWORD = System.getenv().getOrDefault("DB_PASSWORD", "");
    private static final String SCHEMA = "v12_check";
    private static final String TENANT_ONE = "00000000-0000-0000-0000-000000000001";

    private static final List<String> TABLES = List.of(
            "users", "customers", "progress_measurements", "photos", "documents", "payments",
            "meetings", "timeline_events", "todos", "expenses", "signature_requests");

    private Flyway flyway(String target) {
        var config = Flyway.configure()
                .dataSource(URL, USER, PASSWORD)
                .schemas(SCHEMA)
                .cleanDisabled(false)
                .locations("classpath:db/migration");
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }

    @Test
    void existingRowsMoveToTenantOne() throws SQLException {
        flyway(null).clean();
        flyway("11").migrate();

        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("insert into users (email, password_hash, name, business_name, created_at) values ('coach@x.test', 'h', 'Coach', 'Doreen Coaching', '2026-01-01')");
            s.execute("insert into users (email, password_hash, name, created_at) values ('later@x.test', 'h', 'Later', '2026-02-01')");
            s.execute("""
                    insert into customers (id, name, source, status, program, start_date, start_weight, target_weight, current_weight)
                    values ('11111111-1111-1111-1111-111111111111', 'Client', 'instagram', 'active', 'P', '2026-01-01', 80, 70, 78)""");
            String cid = "'11111111-1111-1111-1111-111111111111'";
            s.execute("insert into progress_measurements (customer_id, date, weight) values (" + cid + ", '2026-01-02', 79)");
            s.execute("insert into photos (customer_id, type, storage_key, date) values (" + cid + ", 'front', 'k1', '2026-01-02')");
            s.execute("insert into documents (customer_id, type, name, storage_key, date) values (" + cid + ", 'agreement', 'n', 'k2', '2026-01-02')");
            s.execute("insert into payments (customer_id, amount, date, status) values (" + cid + ", 500, '2026-01-02', 'paid')");
            s.execute("insert into meetings (customer_id, date, time, type) values (" + cid + ", '2026-01-03', '10:00', 'zoom')");
            s.execute("insert into timeline_events (customer_id, type, date) values (" + cid + ", 'customer_created', '2026-01-01')");
            s.execute("insert into todos (text) values ('t')");
            s.execute("insert into expenses (amount, date, category, description) values (10, '2026-01-02', 'other', 'd')");
            s.execute("""
                    insert into signature_requests (token_hash, customer_name, customer_id_number, customer_address, program, agreement_date)
                    values ('hash', 'Client', '123', 'Addr', 'P', '2026-01-01')""");
        }

        Map<String, Long> before = counts();
        assertThat(before.values()).allMatch(n -> n >= 1L);

        flyway(null).migrate();

        assertThat(counts()).isEqualTo(before);
        try (Connection c = connect(); Statement s = c.createStatement()) {
            for (String table : TABLES) {
                assertThat(single(s, "select count(*) from " + table + " where tenant_id <> '" + TENANT_ONE + "'"))
                        .as("rows outside tenant #1 in " + table).isEqualTo(0L);
            }
            assertThat(strings(s, "select name from tenants")).containsExactly("Doreen Coaching");
            assertThat(strings(s, "select platform_admin::text from users order by created_at")).containsExactly("true", "false");
        }
    }

    @Test
    void emptyDatabaseGetsTenantOneNamedFallback() throws SQLException {
        flyway(null).clean();
        flyway(null).migrate();

        try (Connection c = connect(); Statement s = c.createStatement()) {
            assertThat(strings(s, "select id::text || '|' || name from tenants")).containsExactly(TENANT_ONE + "|Tenant 1");
        }
    }

    private Connection connect() throws SQLException {
        Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
        try (Statement s = c.createStatement()) {
            s.execute("set search_path to " + SCHEMA);
        }
        return c;
    }

    private Map<String, Long> counts() throws SQLException {
        Map<String, Long> result = new LinkedHashMap<>();
        try (Connection c = connect(); Statement s = c.createStatement()) {
            for (String table : TABLES) {
                result.put(table, single(s, "select count(*) from " + table));
            }
        }
        return result;
    }

    private static long single(Statement s, String sql) throws SQLException {
        try (ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static List<String> strings(Statement s, String sql) throws SQLException {
        List<String> out = new ArrayList<>();
        try (ResultSet rs = s.executeQuery(sql)) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        }
        return out;
    }
}
