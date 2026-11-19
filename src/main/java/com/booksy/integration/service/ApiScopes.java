package com.booksy.integration.service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** FG-W5-11: the scopes an API key can carry. Anything else is refused when the key is made. */
public final class ApiScopes {

    public static final String READ_BOOKINGS = "read:bookings";
    public static final String WRITE_BOOKINGS = "write:bookings";
    public static final String READ_CLIENTS = "read:clients";
    public static final String READ_SERVICES = "read:services";

    public static final String READ_SALES = "read:sales";

    public static final List<String> ALL = List.of(READ_BOOKINGS, WRITE_BOOKINGS, READ_CLIENTS, READ_SERVICES, READ_SALES);

    private ApiScopes() {}

    /** The requested scopes, de-duplicated, in catalogue order; 400 on none or an unknown one. */
    public static Set<String> validate(List<String> requested) {
        if (requested == null || requested.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pick at least one scope");
        }
        for (String s : requested) {
            if (!ALL.contains(s)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown scope: " + s);
        }
        Set<String> out = new LinkedHashSet<>();
        for (String s : ALL) if (requested.contains(s)) out.add(s);
        return out;
    }
}
