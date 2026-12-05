package com.booksy.platform.ops;

import java.util.Set;

/**
 * Pure rule for the link-health check. 429/503/timeouts are UNCHECKED (the site did not answer, which says nothing
 * about the link); only 2 consecutive real failures (404, other 5xx, wrong code) become FAIL.
 */
final class LinkHealthRule {

    private LinkHealthRule() {}

    static final String OK = "OK";
    static final String FAIL = "FAIL";
    static final String UNCHECKED = "UNCHECKED";
    static final String NOT_PUBLIC = "NOT_PUBLIC";
    static final int FAILS_TO_REPORT = 2;

    /** What one raw HTTP attempt means. http == null means timeout / connect error. */
    static String classify(Integer http, Set<Integer> okCodes, boolean expectedMissing) {
        if (http == null || http == 429 || http == 503) return UNCHECKED;
        if (okCodes.contains(http)) return OK;
        return expectedMissing ? NOT_PUBLIC : FAIL;
    }

    /** Per-link memory between checks. */
    record State(String lastGoodStatus, int consecutiveFails) {
        static final State EMPTY = new State(null, 0);
    }

    /** Result of applying a raw status to the previous state. */
    record Outcome(String displayStatus, String note, State next) {}

    static Outcome apply(State prev, String raw, Integer http) {
        State p = prev == null ? State.EMPTY : prev;
        switch (raw) {
            case OK:
            case NOT_PUBLIC:
                return new Outcome(raw, null, new State(raw, 0));
            case UNCHECKED: {
                String note = "Yoxlanmadı: sayt cavab vermədi" + (http == null ? "" : " (" + http + ")");
                // keep the last known good result for display; counter untouched
                return new Outcome(UNCHECKED, note, p);
            }
            default: {
                int fails = p.consecutiveFails() + 1;
                if (fails >= FAILS_TO_REPORT) {
                    return new Outcome(FAIL, null, new State(p.lastGoodStatus(), fails));
                }
                String shown = p.lastGoodStatus() != null ? p.lastGoodStatus() : UNCHECKED;
                String note = "Yoxlanmadı: ilk uğursuz yoxlama (" + http + "), təkrar yoxlanacaq";
                return new Outcome(shown, note, new State(p.lastGoodStatus(), fails));
            }
        }
    }
}
