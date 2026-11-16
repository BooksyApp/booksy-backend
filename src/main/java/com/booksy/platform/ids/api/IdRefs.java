package com.booksy.platform.ids.api;

/**
 * UUID phase 2, for ids inside {@code Map} request bodies: a JSON number, a numeric string or a
 * public UUID string becomes the internal id; null stays null. Unscoped, like {@code @IdOf}: the
 * service keeps its tenant check. Anything else is an IllegalArgumentException (400), an unknown
 * UUID a {@link PublicIdNotFoundException} (404).
 */
public final class IdRefs {

    private IdRefs() {}

    public static Long toId(PublicIds ids, PublicIdKind kind, Object value) {
        if (value == null) return null;
        if (value instanceof Number n) return n.longValue();
        String raw = String.valueOf(value).trim();
        if (raw.isEmpty()) return null;
        IdRef ref = IdRef.parse(raw);
        if (ref == null) throw new IllegalArgumentException("Not an id: " + kind);
        if (!ref.isUuid()) return ref.numeric();
        return ids.find(kind, ref.uuid()).orElseThrow(() -> new PublicIdNotFoundException(kind, ref.uuid()));
    }

    /** A copy of {@code body} with the id under {@code key} (if present) made internal. */
    public static java.util.Map<String, Object> withId(PublicIds ids, java.util.Map<String, Object> body, String key,
            PublicIdKind kind) {
        if (body == null || !body.containsKey(key)) return body;
        java.util.Map<String, Object> copy = new java.util.LinkedHashMap<>(body);
        copy.put(key, toId(ids, kind, body.get(key)));
        return copy;
    }
}
