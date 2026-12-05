package com.booksy.platform.admin;

import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Settings change history with the previous value, and revert through the normal settings write path. */
@RestController
@RequestMapping("/api/admin/settings/history")
@PreAuthorize("hasRole('ADMIN')")
public class SettingsHistoryController {

    private final JdbcTemplate jdbc;
    private final PlatformAdminService admin;

    public SettingsHistoryController(JdbcTemplate jdbc, PlatformAdminService admin) {
        this.jdbc = jdbc;
        this.admin = admin;
    }

    @GetMapping
    public List<Map<String, Object>> history(@RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String key) {
        int lim = Math.max(1, Math.min(limit, 200));
        String k = key == null || key.isBlank() ? null : key.trim();
        return jdbc.query("SELECT id, at, changed_by, key, old_value, new_value, masked FROM settings_changes"
                + (k == null ? "" : " WHERE key = ?") + " ORDER BY at DESC, id LIMIT ?", (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString("id"));
                    m.put("at", rs.getTimestamp("at").toLocalDateTime().toInstant(ZoneOffset.UTC).toString());
                    m.put("by", rs.getString("changed_by"));
                    m.put("key", rs.getString("key"));
                    m.put("oldValue", rs.getString("old_value"));
                    m.put("newValue", rs.getString("new_value"));
                    m.put("masked", rs.getBoolean("masked"));
                    return m;
                }, k == null ? new Object[] {lim} : new Object[] {k, lim});
    }

    @PostMapping("/{id}/revert")
    @Transactional
    public Map<String, Object> revert(Authentication auth, @PathVariable String id,
            @RequestParam(defaultValue = "false") boolean force) {
        UUID uuid;
        try {
            uuid = UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Dəyişiklik tapılmadı");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT key, old_value, new_value, masked FROM settings_changes WHERE id = ?", uuid);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Dəyişiklik tapılmadı");
        Map<String, Object> r = rows.get(0);
        String key = String.valueOf(r.get("key"));
        List<String> cur = jdbc.query("SELECT value FROM platform_settings WHERE key = ?", (rs, i) -> rs.getString(1), key);
        if (cur.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Ayar artıq mövcud deyil");
        String recordedNew = (String) r.get("new_value");
        switch (SettingsChangeRules.revertVerdict(Boolean.TRUE.equals(r.get("masked")), cur.get(0), recordedNew, force)) {
            case MASKED -> throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Gizli açar geri qaytarıla bilməz: köhnə dəyər saxlanmayıb");
            case CURRENT_DIFFERS -> throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Ayar bu dəyişiklikdən sonra yenidən dəyişib. Yenə də qaytarmaq üçün force=true göndərin");
            default -> { }
        }
        String actor = auth == null || auth.getName() == null ? "unknown" : auth.getName();
        String oldValue = (String) r.get("old_value");
        admin.revertSetting(actor, key, oldValue == null ? "" : oldValue, uuid.toString());
        return Map.of("ok", true, "message", key + " əvvəlki dəyərinə qaytarıldı");
    }
}
