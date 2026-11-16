package com.booksy.platform.ids.web;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import com.booksy.platform.ids.api.PublicIdFlip;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * The Spring-side entry point: also takes records/DTOs (and lists of them), converted to a
 * Map tree with the application's ObjectMapper before the ids are flipped.
 */
@Component
public class PublicIdFlipper {
    private final PublicIds ids;
    private final ObjectMapper mapper;

    public PublicIdFlipper(PublicIds ids, ObjectMapper mapper) {
        this.ids = ids;
        this.mapper = mapper;
    }

    public <T> T flip(Object body, PublicIdKind idKind) {
        return flip(body, idKind, Map.of());
    }

    public <T> T flip(Object body, PublicIdKind idKind, Map<String, PublicIdKind> extra) {
        return flip(body, idKind, extra, Map.of());
    }

    @SuppressWarnings("unchecked")
    public <T> T flip(Object body, PublicIdKind idKind, Map<String, PublicIdKind> extra, Map<String, PublicIdKind> nestedIds) {
        if (body == null) return null;
        Object tree = isTree(body) ? body : mapper.convertValue(body, Object.class);
        return (T) PublicIdFlip.flip(ids, tree, idKind, extra, nestedIds);
    }

    /**
     * As {@link #flip(Object, PublicIdKind, Map, Map)}, as a JsonNode: the form a ResponseBodyAdvice
     * must return, because Spring serializes a body with the handler's DECLARED type when the
     * value is assignable to it (a Map list declared as {@code List<SomeDto>} would fail).
     */
    public com.fasterxml.jackson.databind.JsonNode flipToTree(Object body, PublicIdKind idKind, Map<String, PublicIdKind> extra,
            Map<String, PublicIdKind> nestedIds) {
        return mapper.valueToTree(flip(body, idKind, extra, nestedIds));
    }

    private static boolean isTree(Object o) {
        if (o instanceof Map<?, ?> m) return m.values().stream().allMatch(PublicIdFlipper::isTreeValue);
        if (o instanceof Collection<?> c) return c.stream().allMatch(PublicIdFlipper::isTreeValue);
        return false;
    }

    private static boolean isTreeValue(Object v) {
        return v == null || v instanceof CharSequence || v instanceof Number || v instanceof Boolean
                || v instanceof UUID || v instanceof Enum<?> || v instanceof java.util.Date
                || v instanceof java.time.temporal.TemporalAccessor || isTree(v);
    }
}
