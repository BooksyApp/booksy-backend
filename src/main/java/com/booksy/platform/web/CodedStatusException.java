package com.booksy.platform.web;

import java.util.Map;

import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;

/** A {@link ResponseStatusException} that also carries a stable machine code so clients can localize the message. */
public class CodedStatusException extends ResponseStatusException {
    private final String code;
    private final Map<String, Object> extras;

    public CodedStatusException(HttpStatusCode status, String reason, String code) {
        this(status, reason, code, Map.of());
    }

    /** {@code extras} are added to the problem body next to {@code code} (e.g. retryAfterSeconds). */
    public CodedStatusException(HttpStatusCode status, String reason, String code, Map<String, Object> extras) {
        super(status, reason);
        this.code = code;
        this.extras = extras == null ? Map.of() : Map.copyOf(extras);
    }

    public String getCode() {
        return code;
    }

    public Map<String, Object> getExtras() {
        return extras;
    }
}
