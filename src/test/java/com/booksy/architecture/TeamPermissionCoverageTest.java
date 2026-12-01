package com.booksy.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import com.booksy.platform.security.TeamPermission;
import com.booksy.platform.security.TeamPermissionsProbe;

/**
 * PERMS-2026-12: every route the salon panel can call has a line in TeamPermissions — a
 * permission key, "any team member", or owner-only. A new controller route with no line fails
 * the build here (and is refused to every team member at runtime) until someone decides which
 * permission it needs. Every key a role can hold must also be enforced somewhere.
 */
class TeamPermissionCoverageTest {

    @Test
    void everyHubRouteHasAPermissionRule() {
        TreeSet<String> unmapped = new TreeSet<>();
        int routes = 0;
        for (var r : TeamPermissionsProbe.hubRoutes()) {
            routes++;
            if (!TeamPermissionsProbe.hasRule(r[0], r[1])) unmapped.add(r[0] + " " + r[2] + "  (" + r[3] + ")");
        }
        assertThat(routes).as("hub routes were found").isGreaterThan(450);
        assertThat(unmapped)
                .as("hub routes with no permission rule — add a line to TeamPermissions.RULES "
                        + "(a key, member(...) for anyone on the team, or owner(...))")
                .isEmpty();
    }

    @Test
    void everyAssignableKeyIsEnforced() {
        Set<TeamPermission> used = TeamPermissionsProbe.enforcedKeys();
        Set<TeamPermission> unused = EnumSet.noneOf(TeamPermission.class);
        for (TeamPermission p : TeamPermission.values()) if (!used.contains(p)) unused.add(p);
        assertThat(unused).as("keys no rule or filter check enforces").isEmpty();
    }

    @Test
    void everyKeyIsUniqueTranslatedAndInAKnownModule() {
        Set<String> keys = new HashSet<>();
        for (TeamPermission p : TeamPermission.values()) {
            assertThat(keys.add(p.key())).as("duplicate " + p.key()).isTrue();
            assertThat(p.key()).matches("[a-z_]+\\.[a-z_]+");
            assertThat(p.key()).startsWith(p.ownerOnly() ? "owner." : "");
            assertThat(TeamPermission.MODULES).containsKey(p.module());
            for (String text : new String[] {p.label(), p.labelAz(), p.labelRu(), p.description(), p.descriptionAz(),
                    p.descriptionRu(), p.group(), p.groupAz(), p.groupRu()}) {
                assertThat(text).as(p.key()).isNotBlank();
            }
        }
        assertThat(keys).hasSizeGreaterThan(150);
    }
}
