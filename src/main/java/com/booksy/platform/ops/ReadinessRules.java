package com.booksy.platform.ops;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure scoring of a salon's readiness. The blocking checks mirror what the customer flow needs
 * (PublicStudioService.LISTED_SALON + SalonReadiness: approved, not suspended, online booking on,
 * a category, an active priced service, enabled opening hours, a visible team member who works).
 * Photos and address/map pin only move the score, they never block bookings.
 */
final class ReadinessRules {

    /** Raw facts about one salon, as read in one batch query. */
    record Facts(long businessId, String approvalStatus, String status, boolean suspended, boolean onlineBooking,
                 String category, long services, long hours, long staff, long staffWithHours, long photos,
                 boolean hasCover, String address, boolean hasPin) {}

    private ReadinessRules() {}

    static Map<String, Object> evaluate(Facts f) {
        List<Map<String, Object>> checks = new ArrayList<>();
        int score = 0;
        int blockers = 0;
        boolean canBook = true;

        boolean approved = !f.suspended() && "APPROVED".equals(f.approvalStatus())
                && (f.status() == null || "ACTIVE".equals(f.status()));
        String approvedProblem = null;
        if (!approved) {
            if (f.suspended()) approvedProblem = "Salon dayandırılıb";
            else if ("REJECTED".equals(f.approvalStatus())) approvedProblem = "Müraciət rədd edilib";
            else if (!"APPROVED".equals(f.approvalStatus())) approvedProblem = "Təsdiq gözləyir";
            else approvedProblem = "Salon aktiv deyil";
        }
        checks.add(check("APPROVED", "Salon təsdiqlənib", approvedProblem, "settings"));
        score += add(approved, 15);

        boolean booking = f.onlineBooking();
        checks.add(check("BOOKING_OPEN", "Onlayn rezerv açıqdır", booking ? null : "Onlayn rezerv söndürülüb", "settings"));
        score += add(booking, 10);

        boolean category = f.category() != null && !f.category().isBlank();
        checks.add(check("CATEGORY", "Kateqoriya seçilib", category ? null : "Kateqoriya seçilməyib", "profile"));
        score += add(category, 5);

        boolean services = f.services() > 0;
        checks.add(check("SERVICES", "Xidmətlər əlavə olunub", services ? null : "Heç bir xidmət yoxdur", "services"));
        score += add(services, 15);

        boolean hours = f.hours() > 0;
        checks.add(check("HOURS", "İş saatları təyin olunub", hours ? null : "İş saatları təyin olunmayıb", "hours"));
        score += add(hours, 15);

        boolean team = f.staffWithHours() > 0;
        String teamProblem = team ? null
                : f.staff() == 0 ? "Aktiv işçi yoxdur" : "İşçilərin iş saatları təyin olunmayıb";
        checks.add(check("TEAM", "Rezerv qəbul edən işçi var", teamProblem, "team"));
        score += add(team, 15);

        boolean photos = f.photos() > 0 || f.hasCover();
        checks.add(check("PHOTOS", "Şəkillər əlavə olunub", photos ? null : "Heç bir şəkil yoxdur", "photos"));
        score += add(photos, 15);

        boolean address = f.address() != null && !f.address().isBlank() && f.hasPin();
        String addressProblem = address ? null
                : f.address() == null || f.address().isBlank() ? "Ünvan yazılmayıb" : "Xəritə nöqtəsi qoyulmayıb";
        checks.add(check("ADDRESS", "Ünvan və xəritə nöqtəsi", addressProblem, "profile"));
        score += add(address, 10);

        for (Map<String, Object> c : checks) {
            if (Boolean.FALSE.equals(c.get("ok")) && Boolean.TRUE.equals(c.get("blocking"))) {
                blockers++;
                canBook = false;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("businessId", f.businessId());
        out.put("score", Math.min(100, score));
        out.put("canTakeBookings", canBook);
        out.put("checks", checks);
        out.put("blockers", blockers);
        return out;
    }

    private static int add(boolean ok, int weight) {
        return ok ? weight : 0;
    }

    private static final java.util.Set<String> QUALITY_ONLY = java.util.Set.of("PHOTOS", "ADDRESS");

    private static Map<String, Object> check(String key, String label, String problem, String fixTab) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("key", key);
        c.put("ok", problem == null);
        c.put("label", label);
        c.put("problem", problem);
        c.put("fixTab", fixTab);
        c.put("blocking", !QUALITY_ONLY.contains(key));
        return c;
    }
}
