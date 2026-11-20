package com.booksy.platform.web;

import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;

/** A {@link ResponseStatusException} that also carries a stable machine code so clients can localize the message. */
public class CodedStatusException extends ResponseStatusException {
    private final String code;

    public CodedStatusException(HttpStatusCode status, String reason, String code) {
        super(status, reason);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
