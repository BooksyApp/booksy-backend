package com.booksy.platform.ids.api;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * UUID phase 2, input side for untyped {@code Map} request bodies that services parse by hand
 * ({@code toInt(body.get("staffId"))}): every well-known reference key ({@link PublicIdFlip#WELL_KNOWN},
 * its {@code *Ids} list form, plus {@code extra}) holding a public UUID string is replaced by the
 * internal id, at any depth (line items, tips, tenders). Numbers and everything else pass
 * through untouched, so the service code stays as it is. An unknown UUID is a 404.
 */
public final class InboundIds {

    private InboundIds() {}

    public static <T> T normalize(PublicIds ids, T body, Map<String, PublicIdKind> extra) {
        return normalize(ids, body, extra, java.util.Set.of());
    }

    /**
     * As above, but {@code keep} keys are left exactly as sent — for references the service
     * already resolves itself from their public form (e.g. the till's appointment refs).
     */
    @SuppressWarnings("unchecked")
    public static <T> T normalize(PublicIds ids, T body, Map<String, PublicIdKind> extra, java.util.Set<String> keep) {
        Map<String, PublicIdKind> keys = new HashMap<>();
        PublicIdFlip.WELL_KNOWN.forEach((k, v) -> {
            keys.put(k, v);
            keys.put(k + "s", v);
        });
        if (extra != null) keys.putAll(extra);
        if (keep != null) keep.forEach(keys::remove);
        return (T) walk(ids, body, keys);
    }

    private static Object walk(PublicIds ids, Object node, Map<String, PublicIdKind> keys) {
        if (node instanceof Map<?, ?> m) {
            Map<Object, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                PublicIdKind kind = keys.get(String.valueOf(e.getKey()));
                Object v = e.getValue();
                if (kind != null && v instanceof String s && IdRef.isCanonicalUuid(s.trim())) {
                    out.put(e.getKey(), IdRefs.toId(ids, kind, s));
                } else if (kind != null && v instanceof Collection<?> c) {
                    List<Object> l = new ArrayList<>();
                    for (Object x : c) {
                        l.add(x instanceof String s && IdRef.isCanonicalUuid(s.trim()) ? IdRefs.toId(ids, kind, s) : walk(ids, x, keys));
                    }
                    out.put(e.getKey(), l);
                } else {
                    out.put(e.getKey(), walk(ids, v, keys));
                }
            }
            return out;
        }
        if (node instanceof Collection<?> c) {
            List<Object> l = new ArrayList<>();
            for (Object x : c) l.add(walk(ids, x, keys));
            return l;
        }
        return node;
    }
}
