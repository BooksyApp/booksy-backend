package com.booksy.business.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The categories a salon can belong to.
 *
 * They used to be two hardcoded arrays in the signup wizard and a free-text box on the
 * business profile, so the same trade was stored three different ways and the customer
 * app — which groups salons by this field — showed each spelling as its own category.
 * Public, because the customer app needs the list to label and order its category rows
 * before anyone has signed in.
 */
@RestController
@RequestMapping("/api/public/business-categories")
@RequiredArgsConstructor
public class PublicBusinessCategoryController {

    private final JdbcTemplate jdbc;

    private static final java.util.Set<String> LOCALES = java.util.Set.of("az", "en", "ru", "pl");

    /**
     * {@code name} is the stable key (English) that salons store and the web filters by —
     * unchanged so no client breaks. {@code label} is the name to show, in the request
     * locale ({@code ?locale=} wins over {@code Accept-Language}); a blank translation falls
     * back to English. {@code names} carries all four for clients that pick their own.
     */
    @GetMapping
    public List<Map<String, Object>> list(
            @RequestParam(required = false) String locale,
            @RequestHeader(value = "Accept-Language", required = false) String acceptLanguage) {
        String loc = pickLocale(locale, acceptLanguage);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT slug, name, name_az, name_ru, name_pl FROM business_categories "
                        + "WHERE active ORDER BY sort_order, name");
        List<Map<String, Object>> out = new java.util.ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            String en = String.valueOf(r.get("name"));
            Map<String, String> names = new java.util.LinkedHashMap<>();
            names.put("en", en);
            names.put("az", orEn(r.get("name_az"), en));
            names.put("ru", orEn(r.get("name_ru"), en));
            names.put("pl", orEn(r.get("name_pl"), en));
            Map<String, Object> o = new java.util.LinkedHashMap<>();
            o.put("slug", r.get("slug"));
            o.put("name", en);
            o.put("label", names.get(loc));
            o.put("names", names);
            out.add(o);
        }
        return out;
    }

    private static String orEn(Object v, String en) {
        return v == null || v.toString().isBlank() ? en : v.toString().trim();
    }

    static String pickLocale(String param, String acceptLanguage) {
        if (param != null) {
            String p = param.trim().toLowerCase(java.util.Locale.ROOT);
            if (p.length() >= 2 && LOCALES.contains(p.substring(0, 2))) return p.substring(0, 2);
        }
        if (acceptLanguage != null) {
            for (String part : acceptLanguage.split(",")) {
                String tag = part.split(";")[0].trim().toLowerCase(java.util.Locale.ROOT);
                if (tag.length() >= 2 && LOCALES.contains(tag.substring(0, 2))) return tag.substring(0, 2);
            }
        }
        return "en";
    }
}
