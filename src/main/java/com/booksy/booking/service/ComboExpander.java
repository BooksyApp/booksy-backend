package com.booksy.booking.service;

import java.util.ArrayList;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * B-05 / M-04: a combo (a {@code services} row that is also in {@code visit_packages}) is not one long service.
 * Before the basket planner runs, each combo item is replaced by its steps, chained in order, every step by a
 * master who can do that step (the step's required specialist when the package names one). The planner then
 * plans, shows and books exactly that. A combo with no steps cannot be expanded and is reported, never offered.
 */
@Service
public class ComboExpander {

    /** Where an expanded item came from: the requested item's index, and the combo when it was one. */
    public record Origin(int index, Long packageId, String packageName, int step) {}

    public record Problem(int index, long serviceId, String code) {}

    public record Expanded(List<BasketPlanner.Item> items, List<Origin> origins, List<Problem> problems) {
        /** A basket with no combo in it: every item is its own origin. */
        public static Expanded plain(List<BasketPlanner.Item> items) {
            List<Origin> o = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) o.add(new Origin(i, null, null, 0));
            return new Expanded(items, o, List.of());
        }

        public boolean hasCombo() {
            return origins.stream().anyMatch(o -> o.packageId() != null);
        }
    }

    private final JdbcTemplate jdbc;
    private final PackagePlanner packages;

    public ComboExpander(JdbcTemplate jdbc, PackagePlanner packages) {
        this.jdbc = jdbc;
        this.packages = packages;
    }

    public Expanded expand(long businessId, List<BasketPlanner.Item> asked) {
        List<BasketPlanner.Item> items = new ArrayList<>();
        List<Origin> origins = new ArrayList<>();
        List<Problem> problems = new ArrayList<>();
        for (int i = 0; i < asked.size(); i++) {
            BasketPlanner.Item it = asked.get(i);
            boolean combo = Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM visit_packages p JOIN services s ON s.id = p.service_id "
                    + "WHERE p.service_id = ? AND s.business_id = ?)", Boolean.class, it.serviceId(), businessId));
            if (!combo) {
                items.add(it);
                origins.add(new Origin(i, null, null, 0));
                continue;
            }
            PackagePlanner.Def def = packages.load(businessId, it.serviceId()).orElse(null);
            if (def == null || def.steps().isEmpty()) {
                problems.add(new Problem(i, it.serviceId(), "COMBO_NO_STEPS"));
                continue;
            }
            for (PackagePlanner.Step s : def.steps()) {
                // V416: the salon's "time between services" travels with the step, so the chain waits for it.
                items.add(new BasketPlanner.Item(s.serviceId(), s.staffId(), s.staffId() == null, s.gapBefore()));
                origins.add(new Origin(i, def.packageServiceId(), def.name(), s.index()));
            }
        }
        if (items.size() > BasketPlanner.MAX_ITEMS && problems.isEmpty()) {
            problems.add(new Problem(asked.size() - 1, asked.get(asked.size() - 1).serviceId(), "TOO_MANY_STEPS"));
        }
        return new Expanded(items, origins, problems);
    }
}
