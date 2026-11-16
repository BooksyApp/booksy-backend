package com.booksy.platform.ids.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * UUID phase 2, output side without touching the handler: on a controller class or method, the
 * response body (DTO, record, Map, list of them) leaves with its internal ids flipped to public
 * UUIDs by {@link PublicIdFlip} — {@code id} as {@link #value()}, well-known reference keys by name
 * ({@link PublicIdFlip#WELL_KNOWN}), plus {@link #keys()} and the {@code id} of objects under
 * {@link #nested()}. A method annotation replaces the class one. Applied by
 * {@code platform.ids.web.IdsOutAdvice}, before the leak guard looks at the body.
 *
 * <pre>{@code @IdsOut(value = PublicIdKind.BUSINESS, nested = @IdsOut.Nest(key = "services", kind = PublicIdKind.SERVICE))}</pre>
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface IdsOut {

    /** The kind of the top-level rows' {@code id}. */
    PublicIdKind value();

    /** Extra id keys at any level (camelCase; snake_case and the *Ids list form match). */
    Key[] keys() default {};

    /** The {@code id} kind of the objects (or arrays of objects) under a key. */
    Nest[] nested() default {};

    /** Leave the body as it is (a method on an annotated controller that returns no ids). */
    boolean skip() default false;

    @Retention(RetentionPolicy.RUNTIME)
    @Target({})
    @interface Key {
        String name();

        PublicIdKind kind();
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target({})
    @interface Nest {
        String key();

        PublicIdKind kind();
    }
}
