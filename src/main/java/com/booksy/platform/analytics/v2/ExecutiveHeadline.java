package com.booksy.platform.analytics.v2;

import java.util.ArrayList;
import java.util.List;

/** The auto-written "state of the business" lines (Azerbaijani). Pure: numbers in, sentences out. */
final class ExecutiveHeadline {

    private ExecutiveHeadline() {}

    static List<String> build(long live, long liveTarget, long bookable, long pendingSalons, long completed, long online, long newCustomers,
            long active7d, long openTickets, long openInbox, int days) {
        List<String> out = new ArrayList<>();
        out.add("Canlı salon: " + live + " / " + liveTarget + (bookable != live ? " (rezerv edilə bilən: " + bookable + ")" : "") + ".");
        if (online == 0) {
            out.add("Son " + days + " gündə onlayn rezerv yoxdur.");
        } else if (online < V2Math.SMALL_N) {
            out.add("Son " + days + " gündə " + online + " onlayn rezerv yaradılıb (10-dan az: faiz hələ mənasızdır), baş tutan: " + completed + ".");
        } else {
            out.add("Son " + days + " gündə " + online + " onlayn rezerv yaradılıb, baş tutan: " + completed + ".");
        }
        out.add("Yeni müştəri: " + newCustomers + ", son 7 gündə aktiv müştəri: " + active7d + ".");
        if (pendingSalons > 0) out.add("Təsdiq gözləyən salon: " + pendingSalons + ".");
        if (openTickets > 0 || openInbox > 0) out.add("Açıq iş: " + openInbox + " gələnlər qutusunda, " + openTickets + " açıq bilet.");
        return out;
    }
}
