package com.booksy.payment;

import java.io.IOException;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.deser.ContextualDeserializer;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import org.springframework.beans.factory.annotation.Autowired;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdRef;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIdNotFoundException;
import com.booksy.platform.ids.api.PublicIds;

/**
 * UUID migration, body FKs: a request-body id ({@code Long}/{@code long}, or the elements of a
 * {@code List<Long>} via {@code contentUsing}) that accepts the legacy number or the row's public
 * UUID. The kind comes from {@link IdOf} on the same field:
 *
 * <pre>{@code @JsonDeserialize(using = IdOfJson.class) @IdOf(PublicIdKind.STAFF) Long staffId}</pre>
 *
 * Resolved unscoped, like the path ids, so the service keeps its tenant check. A malformed or
 * unknown value fails binding (400). Spring's handler instantiator injects {@link PublicIds}.
 */
public class IdOfJson extends StdDeserializer<Long> implements ContextualDeserializer {

    private final transient PublicIds ids;
    private final PublicIdKind kind;

    @Autowired
    public IdOfJson(PublicIds ids) {
        this(ids, null);
    }

    private IdOfJson(PublicIds ids, PublicIdKind kind) {
        super(Long.class);
        this.ids = ids;
        this.kind = kind;
    }

    @Override
    public JsonDeserializer<?> createContextual(DeserializationContext ctxt, BeanProperty property) {
        IdOf a = property == null ? null : property.getAnnotation(IdOf.class);
        return new IdOfJson(ids, a == null ? null : a.value());
    }

    @Override
    public Long deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
        if (p.currentToken() == JsonToken.VALUE_NUMBER_INT) return p.getLongValue();
        String raw = p.getValueAsString();
        if (raw == null || raw.isBlank()) return null;
        IdRef ref = IdRef.parse(raw.trim());
        if (ref == null) return (Long) ctxt.handleWeirdStringValue(Long.class, raw, "not an id");
        if (!ref.isUuid()) return ref.numeric();
        if (kind == null || ids == null) {
            return (Long) ctxt.handleWeirdStringValue(Long.class, raw, "UUID not accepted here");
        }
        return ids.find(kind, ref.uuid()).orElseThrow(() -> new PublicIdNotFoundException(kind, ref.uuid()));
    }
}
