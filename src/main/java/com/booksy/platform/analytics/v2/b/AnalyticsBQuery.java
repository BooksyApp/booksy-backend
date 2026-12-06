package com.booksy.platform.analytics.v2.b;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;

/** The common query params of every B endpoint (bound from the query string). */
public record AnalyticsBQuery(
        String range,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
        Boolean includeTest,
        Boolean compare,
        String grain) {

    boolean test() {
        return Boolean.TRUE.equals(includeTest);
    }

    boolean cmp() {
        return Boolean.TRUE.equals(compare);
    }
}
