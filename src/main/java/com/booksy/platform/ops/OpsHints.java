package com.booksy.platform.ops;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Plain-language cause + suggestion for a failed sign-in, so the founder does not have to read codes.
 * Texts are Azerbaijani. Reads only; never touches a password or token.
 */
@Component
public class OpsHints {

    private final JdbcTemplate jdbc;

    public OpsHints(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * "Still open" for a login_attempts row aliased {@code la}: not closed by an admin, and not a NO_ACCOUNT attempt
     * that was followed by a real account for the same e-mail (those count as handled by themselves).
     */
    public static final String OPEN_ATTEMPT = "la.handled_at IS NULL AND NOT (la.reason = 'NO_ACCOUNT' AND EXISTS ("
            + "SELECT 1 FROM users hu WHERE lower(hu.email) = la.email AND hu.deleted_at IS NULL AND hu.created_at > la.created_at))";

    public static Map<String, Object> hint(String cause, String suggestion, String action) {
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("cause", cause);
        h.put("suggestion", suggestion);
        h.put("action", action);
        return h;
    }

    /** Adds {@code hint} and {@code accountId} to every login-attempt item (items carry email + reason). */
    public void enrichLoginAttempts(List<Map<String, Object>> items) {
        Map<String, Map<String, Object>> accounts = new HashMap<>();
        for (Map<String, Object> m : items) {
            String email = lower((String) m.get("email"));
            if (email == null || accounts.containsKey(email)) continue;
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT id, locked_until FROM users WHERE lower(email) = ? AND deleted_at IS NULL LIMIT 1", email);
            accounts.put(email, rows.isEmpty() ? null : rows.get(0));
        }
        for (Map<String, Object> m : items) {
            String email = lower((String) m.get("email"));
            Map<String, Object> acc = email == null ? null : accounts.get(email);
            m.put("accountId", acc == null ? null : ((Number) acc.get("id")).longValue());
            m.put("hint", loginHint((String) m.get("reason"), email, acc != null));
        }
    }

    Map<String, Object> loginHint(String reason, String email, boolean hasAccount) {
        String r = reason == null ? "" : reason;
        switch (r) {
            case "NO_ACCOUNT": {
                if (hasAccount) {
                    return hint("Bu e-poçtla hesab var, amma giriş alınmadı",
                            "Hesaba baxın: şifrə və ya təsdiq problemi ola bilər", "SEND_PASSWORD_RESET");
                }
                String similar = similarEmail(email);
                String sug = "Qeydiyyatdan keçməyib. Yazdığı e-poçtu yoxla (səhv yazılma ola bilər)";
                if (similar != null) sug += ". Oxşar hesab var: " + similar;
                return hint("Bu e-poçtla hesab yoxdur", sug, "CREATE_ACCOUNT_LINK");
            }
            case "WRONG_PASSWORD":
                return hint("Şifrə səhvdir", "Şifrəni unudub ola bilər. Şifrə yeniləmə linki göndər", "SEND_PASSWORD_RESET");
            case "LOCKED":
                return hint("Çox səhv cəhd səbəbindən hesab müvəqqəti bloklanıb",
                        "Bloku aç və şifrə yeniləmə linki göndər", "UNLOCK_AND_RESET");
            case "EMAIL_NOT_VERIFIED":
                return hint("E-poçt təsdiqlənməyib", "Təsdiq kodunu yenidən göndər", "RESEND_VERIFICATION");
            case "INACTIVE":
                return hint("Hesab deaktivdir", "Hesabı yoxla; lazımdırsa yenidən aktiv et", "NONE");
            default:
                return hint("Naməlum səbəb", "Hesaba baxın", "NONE");
        }
    }

    /** An existing e-mail with the same local part on another domain, or one edit away. Null when none. */
    String similarEmail(String email) {
        if (email == null || !email.contains("@")) return null;
        String local = email.substring(0, email.indexOf('@'));
        String domain = email.substring(email.indexOf('@') + 1);
        if (local.isEmpty()) return null;
        try {
            List<String> cands = jdbc.queryForList(
                    "SELECT lower(email) FROM users WHERE deleted_at IS NULL AND (split_part(lower(email), '@', 1) = ? "
                            + "OR (split_part(lower(email), '@', 2) = ? AND abs(length(email) - ?) <= 1)) LIMIT 50",
                    String.class, local, domain, email.length());
            for (String c : cands) {
                if (c.equals(email)) continue;
                if (c.substring(0, c.indexOf('@')).equals(local) || editDistanceAtMostOne(c, email)) return c;
            }
        } catch (RuntimeException e) {
            // a hint must never break the list
        }
        return null;
    }

    static boolean editDistanceAtMostOne(String a, String b) {
        if (a.equals(b)) return true;
        int la = a.length();
        int lb = b.length();
        if (Math.abs(la - lb) > 1) return false;
        int i = 0;
        while (i < la && i < lb && a.charAt(i) == b.charAt(i)) i++;
        if (la == lb) return a.substring(i + 1).equals(b.substring(i + 1));
        if (la > lb) return a.substring(i + 1).equals(b.substring(i));
        return b.substring(i + 1).equals(a.substring(i));
    }

    static String lower(String s) {
        return s == null || s.isBlank() ? null : s.trim().toLowerCase(Locale.ROOT);
    }

    static final Set<String> ACTIONS = Set.of("UNLOCK", "SEND_PASSWORD_RESET", "RESEND_VERIFICATION",
            "MARK_EMAIL_VERIFIED", "ADD_NOTE");

    static boolean isFuture(LocalDateTime t) {
        return t != null && t.isAfter(LocalDateTime.now());
    }
}
