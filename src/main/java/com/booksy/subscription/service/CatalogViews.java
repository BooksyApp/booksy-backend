package com.booksy.subscription.service;

import java.util.LinkedHashMap;
import java.util.Map;

/** JSON views of the admin-managed catalogues (public UUIDs only, never the internal id). */
final class CatalogViews {

    private CatalogViews() {}

    static Map<String, Object> pack(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(r.get("public_id")));
        m.put("country", r.get("country_code"));
        m.put("channel", r.get("channel"));
        m.put("nameAz", r.get("name_az"));
        m.put("nameEn", r.get("name_en"));
        m.put("nameRu", r.get("name_ru"));
        m.put("quantity", r.get("quantity"));
        m.put("price", r.get("price"));
        m.put("currency", r.get("currency"));
        m.put("active", r.get("active"));
        m.put("sortOrder", r.get("sort_order"));
        return m;
    }

    static Map<String, Object> promotionPackage(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(r.get("public_id")));
        m.put("country", r.get("country_code"));
        m.put("nameAz", r.get("name_az"));
        m.put("nameEn", r.get("name_en"));
        m.put("nameRu", r.get("name_ru"));
        m.put("days", r.get("days"));
        m.put("price", r.get("price"));
        m.put("currency", r.get("currency"));
        m.put("active", r.get("active"));
        m.put("sortOrder", r.get("sort_order"));
        return m;
    }
}
