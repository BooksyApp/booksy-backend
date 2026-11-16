package com.booksy.platform.ids.web;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.Module;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter;
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * UUID phase 2, output side for entities, records and DTOs: a {@code long}/{@code Long}/{@code int}
 * property (or a collection of them) annotated {@link IdOf} is written as the row's public UUID
 * string. The Java value stays the internal id, so services keep working with it.
 *
 * <pre>{@code @IdOf(PublicIdKind.STAFF) private long staffId;   // JSON: "staffId": "5d1e…"}</pre>
 *
 * Lookups go through {@link PublicIds#toPublic}, which caches id → public_id. JDBC Map responses
 * use {@link com.booksy.platform.ids.api.PublicIdFlip} instead.
 */
@Configuration
public class IdOfJsonSerialization {

    @Bean
    Module idOfSerializationModule(ObjectProvider<PublicIds> publicIds) {
        SimpleModule m = new SimpleModule("booqi-idof-serialization");
        m.setSerializerModifier(new BeanSerializerModifier() {
            @Override
            public List<BeanPropertyWriter> changeProperties(SerializationConfig config, BeanDescription desc,
                    List<BeanPropertyWriter> props) {
                for (BeanPropertyWriter w : props) {
                    IdOf idOf = w.getAnnotation(IdOf.class);
                    if (idOf == null && w.getMember() != null) idOf = w.getMember().getAnnotation(IdOf.class);
                    if (idOf == null) idOf = fieldAnnotation(desc.getBeanClass(), w.getName());
                    if (idOf != null) w.assignSerializer(new PublicIdSerializer(idOf.value(), publicIds));
                }
                return props;
            }
        });
        return m;
    }

    /**
     * Records: an annotation on a component (target FIELD/PARAMETER) lands on the private field,
     * not on the accessor Jackson writes through — look the field up by property name.
     */
    static IdOf fieldAnnotation(Class<?> type, String name) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name).getAnnotation(IdOf.class);
            } catch (NoSuchFieldException e) {
                // try the superclass
            }
        }
        return null;
    }

    static final class PublicIdSerializer extends JsonSerializer<Object> {
        private final PublicIdKind kind;
        private final ObjectProvider<PublicIds> ids;

        PublicIdSerializer(PublicIdKind kind, ObjectProvider<PublicIds> ids) {
            this.kind = kind;
            this.ids = ids;
        }

        @Override
        public void serialize(Object value, JsonGenerator gen, SerializerProvider sp) throws IOException {
            if (value instanceof Number n) {
                gen.writeString(one(n.longValue()));
            } else if (value instanceof Collection<?> c) {
                List<Long> nums = new ArrayList<>();
                for (Object o : c) if (o instanceof Number n) nums.add(n.longValue());
                Map<Long, UUID> map = ids.getObject().toPublicAll(kind, nums);
                gen.writeStartArray();
                for (Object o : c) {
                    UUID u = o instanceof Number n ? map.get(n.longValue()) : null;
                    if (u == null) gen.writeNull();
                    else gen.writeString(u.toString());
                }
                gen.writeEndArray();
            } else {
                gen.writeObject(value);
            }
        }

        private String one(long id) {
            if (id == 0) return null; // legacy "none" sentinel → no reference
            try {
                return ids.getObject().toPublic(kind, id).toString();
            } catch (IllegalStateException missing) {
                return null; // the row is gone; never fall back to the number
            }
        }
    }
}
