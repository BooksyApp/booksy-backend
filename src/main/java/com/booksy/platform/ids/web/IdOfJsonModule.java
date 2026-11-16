package com.booksy.platform.ids.web;

import java.io.IOException;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.deser.ContextualDeserializer;
import com.fasterxml.jackson.databind.deser.std.NumberDeserializers;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdRef;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIdNotFoundException;
import com.booksy.platform.ids.api.PublicIds;

/**
 * UUID phase 2, input side for JSON bodies: a request field (or record component) annotated
 * {@code @IdOf(PublicIdKind.X)} of type long/Long/int/Integer — or a {@code List<Long>} of them —
 * accepts the legacy number or the row's public UUID string, and the controller receives the
 * internal id. Same rules as {@link IdOfArgumentResolver}: a plain number or a canonical UUID only
 * (anything else is a 400), an unknown UUID is a 404, resolved unscoped (the service keeps its
 * tenant check). Fields without @IdOf parse exactly as before.
 */
@Component
public class IdOfJsonModule extends SimpleModule {

    public IdOfJsonModule(@Lazy PublicIds publicIds) {
        super("IdOfJsonModule");
        addDeserializer(Long.class, new IdDeserializer<>(publicIds, Long.class, null));
        addDeserializer(Long.TYPE, new IdDeserializer<>(publicIds, Long.TYPE, null));
        addDeserializer(Integer.class, new IdDeserializer<>(publicIds, Integer.class, null));
        addDeserializer(Integer.TYPE, new IdDeserializer<>(publicIds, Integer.TYPE, null));
    }

    static final class IdDeserializer<T> extends StdDeserializer<T> implements ContextualDeserializer {
        private final transient PublicIds publicIds;
        private final Class<T> type;
        private final PublicIdKind kind;

        IdDeserializer(PublicIds publicIds, Class<T> type, PublicIdKind kind) {
            super(type);
            this.publicIds = publicIds;
            this.type = type;
            this.kind = kind;
        }

        @Override
        public JsonDeserializer<?> createContextual(DeserializationContext ctxt, BeanProperty property) {
            IdOf idOf = property == null ? null : property.getAnnotation(IdOf.class);
            if (idOf == null) return NumberDeserializers.find(type, type.getName());
            return new IdDeserializer<>(publicIds, type, idOf.value());
        }

        @Override
        @SuppressWarnings("unchecked")
        public T deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
            long id;
            JsonToken t = p.currentToken();
            if (t == JsonToken.VALUE_NUMBER_INT) {
                id = p.getLongValue();
            } else if (t == JsonToken.VALUE_STRING) {
                String raw = p.getText().trim();
                if (raw.isEmpty()) return (T) getNullValue(ctxt);
                IdRef ref = IdRef.parse(raw);
                if (ref == null) return (T) ctxt.handleWeirdStringValue(type, raw, "not an id");
                if (ref.isUuid()) {
                    id = publicIds.find(kind, ref.uuid()).orElseThrow(() -> new PublicIdNotFoundException(kind, ref.uuid()));
                } else {
                    id = ref.numeric();
                }
            } else {
                return (T) ctxt.handleUnexpectedToken(type, p);
            }
            if (type == Integer.class || type == Integer.TYPE) {
                if (id > Integer.MAX_VALUE || id < Integer.MIN_VALUE) return (T) ctxt.handleWeirdNumberValue(type, id, "out of range");
                return (T) Integer.valueOf((int) id);
            }
            return (T) Long.valueOf(id);
        }

        @Override
        @SuppressWarnings("unchecked")
        public T getNullValue(DeserializationContext ctxt) {
            return type.isPrimitive() ? (T) (type == Long.TYPE ? (Object) 0L : (Object) 0) : null;
        }
    }
}
