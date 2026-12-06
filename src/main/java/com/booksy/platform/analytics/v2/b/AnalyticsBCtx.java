package com.booksy.platform.analytics.v2.b;

import java.util.ArrayList;
import java.util.List;

/** What a panel computation gets: the window, includeTest, the series grain and a place to leave notes. */
public record AnalyticsBCtx(AnalyticsBWindow w, boolean test, String grain, List<String> notes) {

    public static AnalyticsBCtx of(AnalyticsBWindow w, boolean test, String grainParam) {
        return new AnalyticsBCtx(w, test, w.grain(grainParam), new ArrayList<>());
    }

    public AnalyticsBCtx forWindow(AnalyticsBWindow other) {
        return new AnalyticsBCtx(other, test, grain, notes);
    }

    public void note(String text) {
        if (!notes.contains(text)) notes.add(text);
    }
}
