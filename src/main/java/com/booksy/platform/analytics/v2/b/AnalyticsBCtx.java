package com.booksy.platform.analytics.v2.b;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import com.booksy.platform.analytics.v2.V2Window;

/** What a panel computation gets: A's shared window (days, includeTest, week grain) and a place to leave notes. */
public record AnalyticsBCtx(V2Window w, List<String> notes) {

    public static AnalyticsBCtx of(V2Window w) {
        return new AnalyticsBCtx(w, new ArrayList<>());
    }

    public boolean test() {
        return w.includeTest();
    }

    /** "week" or "day": the series grain. */
    public String grain() {
        return w.week() ? "week" : "day";
    }

    public AnalyticsBCtx forWindow(V2Window other) {
        return new AnalyticsBCtx(other, notes);
    }

    /** The same context with a different series grain. */
    public AnalyticsBCtx withWeek(boolean week) {
        return new AnalyticsBCtx(w.withWeek(week), notes);
    }

    /** The context of one series bucket (a day, or the week cut to the window), for per-bucket totals. */
    public AnalyticsBCtx bucketCtx(LocalDate t) {
        LocalDate from = t.isBefore(w.from()) ? w.from() : t;
        LocalDate to = w.week() ? (t.plusDays(6).isAfter(w.to()) ? w.to() : t.plusDays(6)) : t;
        return forWindow(new V2Window(from, to, w.includeTest(), false, w.week(), false));
    }

    /** The bucket start of a UTC wall-time timestamp, in Baku days. */
    public LocalDate bucketOf(Timestamp utcWall) {
        return w.bucketOf(utcWall.toLocalDateTime().atZone(ZoneOffset.UTC).withZoneSameInstant(V2Window.ZONE).toLocalDate());
    }

    public void note(String text) {
        if (!notes.contains(text)) notes.add(text);
    }
}
