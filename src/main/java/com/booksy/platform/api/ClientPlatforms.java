package com.booksy.platform.api;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * Read access to the {@link ClientPlatform} of the current request (set once per request by
 * the platform's ClientPlatformFilter). Returns {@link ClientPlatform#UNKNOWN} outside a request.
 *
 * SECURITY: informational only; the value is client-supplied and untrusted. Never use it for
 * authorization decisions.
 */
public final class ClientPlatforms {

    /** Request attribute holding the parsed {@link ClientPlatform}. */
    public static final String REQUEST_ATTRIBUTE = "booqi.clientPlatform";

    private ClientPlatforms() {
    }

    public static ClientPlatform current() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return ClientPlatform.UNKNOWN;
        }
        Object v = attrs.getAttribute(REQUEST_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return v instanceof ClientPlatform p ? p : ClientPlatform.UNKNOWN;
    }
}
