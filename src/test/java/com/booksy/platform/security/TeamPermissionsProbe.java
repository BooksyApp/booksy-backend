package com.booksy.platform.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Test-only window into the package-private rule table, for tests in other packages. */
public final class TeamPermissionsProbe {

    private TeamPermissionsProbe() {}

    /** {method, sample path, template, handler} for every hub-callable route. */
    public static List<String[]> hubRoutes() {
        List<String[]> out = new ArrayList<>();
        for (HubRoutes.Route r : HubRoutes.all()) out.add(new String[] {r.method(), r.path(), r.template(), r.handler()});
        return out;
    }

    public static boolean hasRule(String method, String path) {
        return TeamPermissions.ruleFor(method, TenantAuthorizationFilter.Resolution.shapePath(path)) != null;
    }

    public static Set<TeamPermission> enforcedKeys() {
        Set<TeamPermission> s = TeamPermissions.keysUsedByRules();
        s.addAll(TeamPermissions.FILTER_CHECKED);
        return s;
    }
}
