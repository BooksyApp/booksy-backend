package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

/**
 * PERMS-2026-12: V422 must change nobody's access. For every salon-panel route and many role
 * shapes (the four presets, every single old key, all of them, none, and 400 random mixes),
 * the frozen 30-key rules ({@link LegacyTeamPermissions}) and the granular rules on the
 * V422-expanded role must agree. {@link #KNOWN_FIXES} lists the only routes allowed to differ,
 * each a hole in the old rules that the granular table closes on purpose.
 */
class PermissionEquivalenceTest {

    /** "METHOD template" -> why the old answer was wrong. */
    static final Map<String, String> KNOWN_FIXES = Map.of(
            "POST /api/staff/business/{businessId}",
            "creates a team member like POST /api/staff (TEAM_INVITE) but only needed TEAM; now staff.create for both");

    /**
     * Routes that name no salon: the filter resolves no business for them, so no role rule
     * ever runs (the old table "refused" them only on paper). They are the signed-in person's
     * own things, listed as member(...) in the new table so the coverage test sees a decision.
     */
    static final java.util.regex.Pattern NO_SALON = java.util.regex.Pattern.compile(
            "^/api/(businesses|uploads|referral(/.*)?|support/tickets(/.*)?|notifications/(inbox|preferences|device-tokens)(/.*)?)$");

    static final List<String> OLD_KEYS = List.copyOf(LegacyPermissions.BUNDLES.keySet());

    /** The role's keys after V422: its bundles, BASE, and the combos it qualifies for. */
    static Set<String> migrated(Set<String> old) {
        Set<String> out = new HashSet<>(LegacyPermissions.expand(old));
        for (TeamPermission p : LegacyPermissions.BASE) out.add(p.key());
        return out;
    }

    static Map<String, Set<String>> roleShapes() {
        Map<String, Set<String>> shapes = new LinkedHashMap<>();
        RolePresets.LEGACY.forEach((k, v) -> shapes.put("preset " + k, v));
        shapes.put("none", Set.of());
        shapes.put("all", Set.copyOf(OLD_KEYS));
        for (String k : OLD_KEYS) shapes.put("only " + k, Set.of(k));
        for (String k : OLD_KEYS) {
            Set<String> s = new HashSet<>(OLD_KEYS);
            s.remove(k);
            shapes.put("all but " + k, s);
        }
        Random rnd = new Random(20261202L);
        for (int i = 0; i < 400; i++) {
            Set<String> s = new TreeSet<>();
            for (String k : OLD_KEYS) if (rnd.nextInt(3) == 0) s.add(k);
            shapes.put("random " + i + " " + s, s);
        }
        return shapes;
    }

    @Test
    void everyRoleKeepsExactlyItsAccessOnEveryRoute() {
        List<HubRoutes.Route> routes = HubRoutes.all();
        assertThat(routes).hasSizeGreaterThan(450);
        List<String> diffs = new ArrayList<>();
        int checks = 0;
        for (Map.Entry<String, Set<String>> shape : roleShapes().entrySet()) {
            Set<String> granular = migrated(shape.getValue());
            for (HubRoutes.Route r : routes) {
                if (KNOWN_FIXES.containsKey(r.key()) || NO_SALON.matcher(r.path()).matches()) continue;
                String path = TenantAuthorizationFilter.Resolution.shapePath(r.path());
                // 2026-12-04: client edit / delete / erase / import / export are platform-admin only now.
                if (TeamPermissions.adminOnlyDenial(r.method(), path) != null) continue;
                boolean before = LegacyTeamPermissions.denial(shape.getValue(), r.method(), path) == null;
                boolean after = TeamPermissions.denial(granular, r.method(), path) == null;
                checks++;
                if (before != after && diffs.size() < 60) {
                    diffs.add(shape.getKey() + ": " + r.key() + " was " + (before ? "allowed" : "refused")
                            + ", now " + (after ? "allowed" : "refused"));
                }
            }
        }
        assertThat(checks).isGreaterThan(200_000);
        assertThat(diffs).isEmpty();
    }

    @Test
    void theKnownFixesOnlyTighten() {
        // POST /api/staff/business/{id}: a role with TEAM but not TEAM_INVITE could create members there.
        Set<String> teamOnly = migrated(Set.of("TEAM"));
        assertThat(LegacyTeamPermissions.denial(Set.of("TEAM"), "POST", "/api/staff/business/1")).isNull();
        assertThat(TeamPermissions.denial(teamOnly, "POST", "/api/staff/business/1")).isNotNull();
        Set<String> invite = migrated(Set.of("TEAM_INVITE"));
        assertThat(TeamPermissions.denial(invite, "POST", "/api/staff/business/1")).isNull();
    }

    @Test
    void anOldAppSavingCoarseKeysGetsTheSameAsTheMigration() {
        for (Set<String> old : RolePresets.LEGACY.values()) {
            assertThat(LegacyPermissions.expand(old)).isEqualTo(new TreeSet<>(migrated(old)));
        }
    }
}
