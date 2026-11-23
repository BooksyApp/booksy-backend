package com.booksy.platform.web;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import com.booksy.platform.api.ClientPlatform;
import com.booksy.platform.api.ClientPlatforms;

/** The {@link ClientPlatform} of the current request; {@link ClientPlatform#UNKNOWN} outside a request. Informational only. */
public final class CurrentClientPlatform {

    private CurrentClientPlatform() {
    }

    public static ClientPlatform current() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return ClientPlatform.UNKNOWN;
        }
        Object v = attrs.getAttribute(ClientPlatforms.REQUEST_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return v instanceof ClientPlatform p ? p : ClientPlatform.UNKNOWN;
    }
}
