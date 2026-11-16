package com.booksy.platform.ids.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * UUID migration, phase 1 (dual input). Put next to {@code @PathVariable}/{@code @RequestParam}
 * on a {@code long}/{@code Long} id: the parameter then binds either the legacy number or the
 * row's public UUID, and the controller always receives the internal id.
 *
 * <pre>{@code @PathVariable @IdOf(PublicIdKind.CLIENT) long id}</pre>
 *
 * The UUID is resolved unscoped (like the number it replaces), so the controller/service keeps
 * its existing tenant check; mapped prefixes are also checked by TenantAuthorizationFilter.
 * A malformed value is a 400, an unknown UUID a 404.
 */
@Target({ElementType.PARAMETER, ElementType.FIELD})
@Retention(RetentionPolicy.RUNTIME)
public @interface IdOf {
    PublicIdKind value();
}
