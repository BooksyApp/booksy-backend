package com.booksy.platform.analytics.v2;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** The query parameters every v2 endpoint shares (bound by Spring from the query string). */
public class V2Query {

    private String range;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate from;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate to;
    private boolean includeTest;
    private boolean compare;
    private String grain;
    private String scope;

    public String getRange() { return range; }
    public void setRange(String range) { this.range = range; }
    public LocalDate getFrom() { return from; }
    public void setFrom(LocalDate from) { this.from = from; }
    public LocalDate getTo() { return to; }
    public void setTo(LocalDate to) { this.to = to; }
    public boolean isIncludeTest() { return includeTest; }
    public void setIncludeTest(boolean includeTest) { this.includeTest = includeTest; }
    public boolean isCompare() { return compare; }
    public void setCompare(boolean compare) { this.compare = compare; }
    public String getGrain() { return grain; }
    public void setGrain(String grain) { this.grain = grain; }
    public String getScope() { return scope; }
    public void setScope(String scope) { this.scope = scope; }

    public V2Window window(int defaultDays) {
        try {
            return V2Window.parse(range, from, to, includeTest, compare, grain, scope, defaultDays, V2Window.today());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Parametr yanlışdır: " + e.getMessage());
        }
    }

    public V2Window window() {
        return window(30);
    }
}
