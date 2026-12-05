package com.booksy.support.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * First-reply time of support tickets (pure rules, no I/O). A ticket's first reply is the first public (not internal)
 * admin message; minutes are measured from the ticket's creation. A ticket with no reply yet counts as an SLA breach
 * once it is older than the SLA, and does not enter the average or the median.
 */
public final class FirstReplyStats {

    /** Same bar as the Overview KPI: a customer waiting longer than this without an answer is past SLA. */
    public static final int SLA_HOURS = 24;

    private FirstReplyStats() {}

    /** One ticket: created, first public admin reply (null when none). */
    public record Ticket(Instant createdAt, Instant firstReplyAt) {}

    public record Result(Double averageMinutes, Double medianMinutes, long answered, long breached, long total) {}

    public static Result of(List<Ticket> tickets, Instant now) {
        List<Double> minutes = new ArrayList<>();
        long breached = 0;
        for (Ticket t : tickets) {
            Duration sla = Duration.ofHours(SLA_HOURS);
            if (t.firstReplyAt() == null) {
                if (Duration.between(t.createdAt(), now).compareTo(sla) > 0) breached++;
                continue;
            }
            Duration took = Duration.between(t.createdAt(), t.firstReplyAt());
            if (took.isNegative()) took = Duration.ZERO;
            minutes.add(took.toSeconds() / 60.0);
            if (took.compareTo(sla) > 0) breached++;
        }
        return new Result(average(minutes), median(minutes), minutes.size(), breached, tickets.size());
    }

    static Double average(List<Double> xs) {
        if (xs.isEmpty()) return null;
        double s = 0;
        for (double x : xs) s += x;
        return round1(s / xs.size());
    }

    static Double median(List<Double> xs) {
        if (xs.isEmpty()) return null;
        List<Double> sorted = new ArrayList<>(xs);
        java.util.Collections.sort(sorted);
        int n = sorted.size();
        double m = n % 2 == 1 ? sorted.get(n / 2) : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2.0;
        return round1(m);
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
