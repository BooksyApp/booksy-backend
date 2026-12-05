package com.booksy.growth.pipeline;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Pure rules of the pipeline v3 board: fit score, "next best action", the daily queue order and the quiet hours.
 * No Spring, no database.
 *
 * <p>fitScore (0..100, clamped) = tier (1/A +35, 2/B +25, 3/C +15) + followers (&gt;=5000 +20, &gt;=2000 +15, &gt;=500 +8)
 * + posts recently active +15 (inactive "yox" -20, "az" 0) + phone/WhatsApp present +10 + multi-staff team signal +10
 * + last post within 30 days +5. fitReason = the two strongest positives, in Azerbaijani.
 *
 * <p>nextBest, first match wins: REPLIED -> "Cavab yaz"; WRITTEN, last contact older than 3 days -> "Təqib yaz";
 * nextStepAt due -> the next step text; TARGET -> "İlk mesaj yaz" (reason = fitReason); AGREED -> "Quraşdırmağa başla"; else null.
 */
final class PipelineFit {

    private PipelineFit() {}

    static final ZoneId BAKU = ZoneId.of("Asia/Baku");
    static final int DAILY_LIMIT = 10;
    static final int STALE_DAYS = 3;
    static final String APP_STORE_LINK = "https://apps.apple.com/az/app/booqi-business-salon-booking/id6839543763";

    private static final Pattern APP_STORE = Pattern.compile("https?://(?:itunes|apps)\\.apple\\.com/[^\\s)\\]>\"'<]*", Pattern.CASE_INSENSITIVE);
    private static final Pattern MULTI_TEAM = Pattern.compile(
            "(\\d+\\s*\\+?\\s*usta|bir neçə|çox usta|komanda|\\b[2-9]\\s*filial|\\b\\d{2,}\\s*filial|şəbəkə)", Pattern.CASE_INSENSITIVE);

    record Fit(int score, String reason) {}

    record Input(String tier, Integer followers, String postsRecently, String phone, String teamSignal, LocalDate lastPostAt) {}

    static int tierNo(String tier) {
        if (tier == null) return 0;
        return switch (tier.trim().toUpperCase(Locale.ROOT)) {
            case "1", "A" -> 1;
            case "2", "B" -> 2;
            case "3", "C" -> 3;
            default -> 0;
        };
    }

    /** 1 active, -1 inactive, 0 unknown/little ("az", "yoxlanmalı", blank). */
    static int postsState(String postsRecently) {
        if (postsRecently == null) return 0;
        String s = postsRecently.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("bəli") || s.startsWith("beli") || s.startsWith("yes")) return 1;
        if (s.startsWith("yox") || s.startsWith("no")) return -1;
        return 0;
    }

    static boolean multiTeam(String teamSignal) {
        if (teamSignal == null) return false;
        String s = teamSignal.toLowerCase(Locale.ROOT);
        if (s.startsWith("tək")) return false;
        return MULTI_TEAM.matcher(s).find();
    }

    static Fit fit(Input in, LocalDate today) {
        int score = 0;
        List<Object[]> positives = new ArrayList<>();   // {points, text}
        int tier = tierNo(in.tier());
        if (tier > 0) {
            int p = tier == 1 ? 35 : tier == 2 ? 25 : 15;
            score += p;
            positives.add(new Object[] {p, tier == 1 ? "Yüksək prioritet" : tier == 2 ? "Orta prioritet" : "Aşağı prioritet"});
        }
        int f = in.followers() == null ? 0 : in.followers();
        if (f >= 5000) {
            score += 20;
            positives.add(new Object[] {20, "5 000+ izləyici"});
        } else if (f >= 2000) {
            score += 15;
            positives.add(new Object[] {15, "2 000+ izləyici"});
        } else if (f >= 500) {
            score += 8;
            positives.add(new Object[] {8, "500+ izləyici"});
        }
        int ps = postsState(in.postsRecently());
        if (ps > 0) {
            score += 15;
            positives.add(new Object[] {15, "Aktiv Instagram"});
        } else if (ps < 0) {
            score -= 20;
        }
        if (in.phone() != null && !in.phone().isBlank()) {
            score += 10;
            positives.add(new Object[] {10, "telefon var"});
        }
        if (multiTeam(in.teamSignal())) {
            score += 10;
            positives.add(new Object[] {10, "çox ustalı komanda"});
        }
        if (in.lastPostAt() != null && !in.lastPostAt().isBefore(today.minusDays(30)) && !in.lastPostAt().isAfter(today)) {
            score += 5;
            positives.add(new Object[] {5, "son paylaşım yeni"});
        }
        score = Math.max(0, Math.min(100, score));
        positives.sort((a, b) -> Integer.compare((Integer) b[0], (Integer) a[0]));   // stable: ties keep insertion order
        StringBuilder reason = new StringBuilder();
        for (int i = 0; i < Math.min(2, positives.size()); i++) {
            if (i > 0) reason.append(", ");
            String t = (String) positives.get(i)[1];
            reason.append(i == 0 ? t : Character.toLowerCase(t.charAt(0)) + t.substring(1));
        }
        return new Fit(score, reason.length() == 0 ? "Məlumat azdır" : reason.toString());
    }

    /** {label, reason} or null. */
    static Map<String, String> nextBest(String stage, String nextStep, Instant nextStepAt, Instant lastContactAt, String fitReason, Instant now) {
        if ("REPLIED".equals(stage)) return nb("Cavab yaz", "Cavab verib: gözləyir");
        if ("WRITTEN".equals(stage) && lastContactAt != null && Duration.between(lastContactAt, now).toDays() >= STALE_DAYS) {
            return nb("Təqib yaz", Duration.between(lastContactAt, now).toDays() + " gün keçib, cavab yoxdur");
        }
        boolean open = !"LIVE".equals(stage) && !"LOST".equals(stage);
        if (open && nextStepAt != null && !nextStepAt.isAfter(now)) {
            return nb(nextStep == null || nextStep.isBlank() ? "Növbəti addım" : nextStep, "Vaxtı çatıb");
        }
        if ("TARGET".equals(stage)) return nb("İlk mesaj yaz", fitReason);
        if ("AGREED".equals(stage)) return nb("Quraşdırmağa başla", null);
        return null;
    }

    private static Map<String, String> nb(String label, String reason) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("label", label);
        m.put("reason", reason);
        return m;
    }

    /** -1 = not in the queue; 0 = due follow-up; 1 = TARGET; 2 = WRITTEN, no reply, older than 3 days. Snoozed (future next step) = -1. */
    static int queueGroup(String stage, Instant nextStepAt, Instant lastContactAt, Instant now) {
        if (!"TARGET".equals(stage) && !"WRITTEN".equals(stage)) return -1;
        if (nextStepAt != null) return nextStepAt.isAfter(now) ? -1 : 0;
        if ("TARGET".equals(stage)) return 1;
        return lastContactAt != null && Duration.between(lastContactAt, now).toDays() >= STALE_DAYS ? 2 : -1;
    }

    record QueueKey(int group, Instant dueAt, int fit, Integer rank, Instant lastContactAt) {}

    static final Comparator<QueueKey> QUEUE_ORDER = Comparator
            .comparingInt(QueueKey::group)
            .thenComparing((QueueKey k) -> k.group() == 0 ? k.dueAt() : null, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing((QueueKey k) -> k.group() == 1 ? -k.fit() : 0)
            .thenComparing(QueueKey::rank, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing((QueueKey k) -> k.group() == 2 ? k.lastContactAt() : null, Comparator.nullsLast(Comparator.naturalOrder()));

    /** After 22:30 or before 08:00 Baku time. */
    static boolean quietHours(ZonedDateTime bakuNow) {
        LocalTime t = bakuNow.withZoneSameInstant(BAKU).toLocalTime();
        return !t.isBefore(LocalTime.of(22, 30)) || t.isBefore(LocalTime.of(8, 0));
    }

    /** 10:00 Baku, `days` days after today (Baku). */
    static Instant followUpAt(Instant now, int days) {
        return now.atZone(BAKU).toLocalDate().plusDays(days).atTime(10, 0).atZone(BAKU).toInstant();
    }

    /** Any apps.apple.com / itunes link that is not exactly the booqi business app link is rewritten to it. */
    static String cleanAppStoreLinks(String text) {
        if (text == null) return null;
        return APP_STORE.matcher(text).replaceAll(m -> {
            String g = m.group();
            int end = g.length();
            while (end > 0 && ".,;:!?".indexOf(g.charAt(end - 1)) >= 0) end--;
            return java.util.regex.Matcher.quoteReplacement(APP_STORE_LINK + g.substring(end));
        });
    }

    /** "2026-12-02" or "02.12.2026"; blank/other -> null. */
    static LocalDate parseDate(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        try {
            if (s.matches("\\d{4}-\\d{2}-\\d{2}")) return LocalDate.parse(s);
            if (s.matches("\\d{1,2}\\.\\d{1,2}\\.\\d{4}")) {
                String[] p = s.split("\\.");
                return LocalDate.of(Integer.parseInt(p[2]), Integer.parseInt(p[1]), Integer.parseInt(p[0]));
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    /** Honest note for the weekly insights. */
    static String weekNote(int replies) {
        if (replies == 0) return "Hələ cavab yoxdur, nəticə çıxarmaq tezdir";
        if (replies == 1) return "Bir cavab çox az məlumatdır";
        if (replies == 2) return "İki cavab hələ az məlumatdır";
        return null;
    }
}
