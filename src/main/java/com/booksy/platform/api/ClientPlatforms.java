package com.booksy.platform.api;

/**
 * Name of the request attribute that carries the {@link ClientPlatform} of the current request
 * (set once per request by the platform's ClientPlatformFilter). The Spring-dependent reader lives in
 * {@code com.booksy.platform.web.CurrentClientPlatform}; this package stays framework-free.
 *
 * SECURITY: the value is informational only; client-supplied and untrusted.
 */
public final class ClientPlatforms {

    /** Request attribute holding the parsed {@link ClientPlatform}. */
    public static final String REQUEST_ATTRIBUTE = "booqi.clientPlatform";

    private ClientPlatforms() {
    }
}
