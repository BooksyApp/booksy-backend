package com.booksy.platform.web;

/**
 * #157: bounded pagination for list endpoints. Callers pass the raw {@code limit} /
 * {@code offset} query params (both optional); this clamps them so an unbounded list
 * endpoint can never return the whole table.
 */
public record PageBounds(int limit, int offset) {

    public static final int DEFAULT_LIMIT = 500;
    public static final int MAX_LIMIT = 1000;

    public static PageBounds of(Integer limit, Integer offset) {
        int l = limit == null ? DEFAULT_LIMIT : Math.min(Math.max(limit, 1), MAX_LIMIT);
        int o = offset == null ? 0 : Math.max(offset, 0);
        return new PageBounds(l, o);
    }
}
