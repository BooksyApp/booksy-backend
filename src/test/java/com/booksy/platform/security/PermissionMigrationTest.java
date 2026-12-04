package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * PERMS-2026-12, V422 on a real Postgres 16: every existing role (seeded presets and custom
 * roles with any mix of the old keys) ends up with exactly the granular keys
 * LegacyPermissions gives it — the set PermissionEquivalenceTest proves keeps its access —
 * and a salon created after V422 is seeded with RolePresets.
 */
@Testcontainers(disabledWithoutDocker = true)
class PermissionMigrationTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private Flyway flyway(String target) {
        return Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    private static Set<String> keys(JdbcTemplate jdbc, long roleId) {
        String[] arr = jdbc.queryForObject("SELECT permissions FROM business_roles WHERE id = ?",
                (rs, i) -> (String[]) rs.getArray(1).getArray(), roleId);
        return new TreeSet<>(Arrays.asList(arr));
    }

    @Test
    void existingRolesKeepTheirAccessAndNewSalonsGetTheGranularPresets() {
        flyway("421").migrate();
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        long owner = jdbc.queryForObject("INSERT INTO users (email, password_hash, role) VALUES "
                + "('perm-owner@example.test', 'x', 'BUSINESS_OWNER') RETURNING id", Long.class);
        long salon = jdbc.queryForObject("INSERT INTO businesses (name, status, owner_id) VALUES ('Old salon', 'ACTIVE', ?) "
                + "RETURNING id", Long.class, owner);

        // Custom roles in every shape PermissionEquivalenceTest checks (names must be unique per salon).
        Map<Long, Set<String>> before = new LinkedHashMap<>();
        int n = 0;
        for (Set<String> shape : PermissionEquivalenceTest.roleShapes().values()) {
            long id = jdbc.queryForObject("INSERT INTO business_roles (business_id, name, permissions) VALUES (?, ?, ?) RETURNING id",
                    Long.class, salon, "Custom " + (n++), shape.toArray(String[]::new));
            before.put(id, shape);
        }
        // The seeded presets (V421) too.
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT id, permissions FROM business_roles WHERE business_id = ? AND system_key IS NOT NULL AND NOT is_owner", salon)) {
            before.put(((Number) r.get("id")).longValue(), keys(jdbc, ((Number) r.get("id")).longValue()));
        }
        assertThat(before).hasSizeGreaterThan(450);

        // V422 translates the old keys; V435 then strips the six client keys only a platform admin may hold.
        flyway("435").migrate();

        for (Map.Entry<Long, Set<String>> e : before.entrySet()) {
            assertThat(keys(jdbc, e.getKey())).as("role " + e.getKey() + " " + e.getValue())
                    .isEqualTo(new TreeSet<>(PermissionEquivalenceTest.migrated(e.getValue())));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_roles WHERE is_owner AND permissions <> '{}'", Integer.class))
                .as("the Owner role is untouched").isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_roles r, unnest(r.permissions) p WHERE p NOT LIKE '%.%'",
                Integer.class)).as("no coarse key is left in storage").isZero();

        // V435: client edit / delete / erase / import / export / fields leave every role.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_roles r, unnest(r.permissions) p WHERE p IN "
                + "('client.edit','client.delete','client.erase','client.import','client.export','client.fields','business.audit_log')",
                Integer.class)).as("admin-only client keys are stripped from every stored role").isZero();

        // V446: three default roles; Receptionist and Cashier staff move to the Administrator role.
        long recep = jdbc.queryForObject("SELECT id FROM business_roles WHERE business_id = ? AND system_key = 'RECEPTIONIST'", Long.class, salon);
        long cashier = jdbc.queryForObject("SELECT id FROM business_roles WHERE business_id = ? AND system_key = 'CASHIER'", Long.class, salon);
        long s1 = jdbc.queryForObject("INSERT INTO staff (business_id, name, role_id) VALUES (?, 'Rita', ?) RETURNING id", Long.class, salon, recep);
        long s2 = jdbc.queryForObject("INSERT INTO staff (business_id, name, role_id) VALUES (?, 'Cem', ?) RETURNING id", Long.class, salon, cashier);
        flyway("446").migrate();
        long admin = jdbc.queryForObject("SELECT id FROM business_roles WHERE business_id = ? AND system_key = 'MANAGER'", Long.class, salon);
        assertThat(jdbc.queryForObject("SELECT role_id FROM staff WHERE id = ?", Long.class, s1)).isEqualTo(admin);
        assertThat(jdbc.queryForObject("SELECT role_id FROM staff WHERE id = ?", Long.class, s2)).isEqualTo(admin);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_roles WHERE system_key IN ('RECEPTIONIST','CASHIER')",
                Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT name FROM business_roles WHERE id = ?", String.class, admin)).isEqualTo("Administrator");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_roles WHERE business_id = ? AND name LIKE 'Custom %'",
                Integer.class, salon)).as("custom roles untouched").isGreaterThan(400);
        assertThat(keys(jdbc, admin)).isEqualTo(new TreeSet<>(RolePresets.PRESETS.get("MANAGER")));
        long spec = jdbc.queryForObject("SELECT id FROM business_roles WHERE business_id = ? AND system_key = 'SPECIALIST'", Long.class, salon);
        assertThat(keys(jdbc, spec)).isEqualTo(new TreeSet<>(RolePresets.PRESETS.get("SPECIALIST")));

        // A salon created now is seeded with exactly Owner, Administrator and Specialist.
        long fresh = jdbc.queryForObject("INSERT INTO businesses (name, status, owner_id) VALUES ('New salon', 'ACTIVE', ?) "
                + "RETURNING id", Long.class, owner);
        for (Map.Entry<String, Set<String>> preset : RolePresets.PRESETS.entrySet()) {
            Long id = jdbc.queryForObject("SELECT id FROM business_roles WHERE business_id = ? AND system_key = ?",
                    Long.class, fresh, preset.getKey());
            assertThat(keys(jdbc, id)).as(preset.getKey()).isEqualTo(new TreeSet<>(preset.getValue()));
        }
        assertThat(jdbc.queryForList("SELECT system_key FROM business_roles WHERE business_id = ? ORDER BY system_key",
                String.class, fresh)).containsExactly("MANAGER", "OWNER", "SPECIALIST");
        List<String> defaults = jdbc.queryForList(
                "SELECT system_key FROM business_roles WHERE business_id = ? AND is_default", String.class, fresh);
        assertThat(defaults).containsExactly("SPECIALIST");
    }
}
