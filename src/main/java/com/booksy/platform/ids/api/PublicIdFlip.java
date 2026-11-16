package com.booksy.platform.ids.api;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * UUID phase 2, output side: rewrites the internal numeric ids in a JDBC-shaped response tree
 * (nested {@code Map}/{@code List}) to public UUID strings, at the controller boundary — so the
 * services (and other modules reading the same Maps) keep their long ids.
 *
 * <pre>{@code
 * return PublicIdFlip.flip(publicIds, rows, Map.of(
 *         "id", PublicIdKind.SALE, "clientId", PublicIdKind.CLIENT, "staffIds", PublicIdKind.STAFF));
 * }</pre>
 *
 * Keys are given camelCase; the snake_case spelling ({@code client_id}) matches too. A value may
 * be a number (→ UUID string), a collection of numbers (→ list of UUID strings), or null (kept).
 * One {@link PublicIds#toPublicAll} query per kind. An id with no row becomes null. Maps are
 * replaced by copies (JDBC maps may be shared); records/DTOs are not walked — give them a UUID
 * field instead.
 */
public final class PublicIdFlip {

    private PublicIdFlip() {}

    @SuppressWarnings("unchecked")
    public static <T> T flip(PublicIds ids, T body, Map<String, PublicIdKind> keys) {
        if (body == null || keys.isEmpty()) return body;
        Map<String, PublicIdKind> byKey = new HashMap<>();
        keys.forEach((k, v) -> {
            byKey.put(k, v);
            byKey.put(snake(k), v);
        });
        Map<PublicIdKind, Set<Long>> wanted = new HashMap<>();
        collect(body, byKey, wanted);
        Map<PublicIdKind, Map<Long, UUID>> resolved = new HashMap<>();
        wanted.forEach((kind, set) -> resolved.put(kind, ids.toPublicAll(kind, set)));
        return (T) rewrite(body, byKey, resolved);
    }

    static String snake(String camel) {
        StringBuilder sb = new StringBuilder();
        for (char c : camel.toCharArray()) {
            if (Character.isUpperCase(c)) sb.append('_').append(Character.toLowerCase(c));
            else sb.append(c);
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    private static void collect(Object n, Map<String, PublicIdKind> byKey, Map<PublicIdKind, Set<Long>> out) {
        if (n instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                PublicIdKind kind = byKey.get(String.valueOf(e.getKey()));
                Object v = e.getValue();
                if (kind != null && v instanceof Number num) {
                    out.computeIfAbsent(kind, k -> new HashSet<>()).add(num.longValue());
                } else if (kind != null && v instanceof Collection<?> c && c.stream().allMatch(x -> x == null || x instanceof Number)) {
                    for (Object x : c) if (x != null) out.computeIfAbsent(kind, k -> new HashSet<>()).add(((Number) x).longValue());
                } else {
                    collect(v, byKey, out);
                }
            }
        } else if (n instanceof Collection<?> c) {
            for (Object x : c) collect(x, byKey, out);
        }
    }

    private static Object rewrite(Object n, Map<String, PublicIdKind> byKey, Map<PublicIdKind, Map<Long, UUID>> res) {
        if (n instanceof Map<?, ?> m) {
            Map<Object, Object> copy = new java.util.LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                PublicIdKind kind = byKey.get(String.valueOf(e.getKey()));
                Object v = e.getValue();
                if (kind != null && v instanceof Number num) {
                    copy.put(e.getKey(), str(res.get(kind).get(num.longValue())));
                } else if (kind != null && v instanceof Collection<?> c && c.stream().allMatch(x -> x == null || x instanceof Number)) {
                    List<Object> l = new ArrayList<>();
                    for (Object x : c) l.add(x == null ? null : str(res.get(kind).get(((Number) x).longValue())));
                    copy.put(e.getKey(), l);
                } else {
                    copy.put(e.getKey(), rewrite(v, byKey, res));
                }
            }
            return copy;
        }
        if (n instanceof List<?> l) {
            List<Object> out = new ArrayList<>(l.size());
            for (Object x : l) out.add(rewrite(x, byKey, res));
            return out;
        }
        return n;
    }

    private static String str(UUID u) {
        return u == null ? null : u.toString();
    }
}
