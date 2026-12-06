package com.booksy.platform.analytics.v2.b;

/** The definition texts of the B analytics (returned in every response's {@code definition}). */
final class AnalyticsBDefs {

    private AnalyticsBDefs() {}

    static final String REAL = " Real (non-test) salons and customers unless includeTest=true; Baku days; AZN.";

    static final String GMV = "Paid GMV = sum of sales.total of COMPLETED sales by sale date. Booking GMV (appointments) is a different number and is never added to it." + REAL;
    static final String COMMISSION = "Commission = settlement_items.commission_amount (PAYMENT rows minus REFUND rows, VOID excluded) by creation day. Take rate = commission / paid GMV of the same window (null when GMV is 0)." + REAL;
    static final String MRR = "MRR = monthly plan price (the salon's own override when it has one) of ACTIVE and PAST_DUE subscriptions; TRIALING is shown apart as trialMrr; ARR = 12 x MRR. Per currency, never converted." + REAL;
    static final String TRIAL = "Trials ended in the window (trial_end passed) and how many of them have a paid invoice from the trial end on. Approximation: exact conversion needs subscription_events." + REAL;
    static final String DUNNING = "Past-due = subscription status PAST_DUE. Overdue invoice = OPEN with at least one failed attempt. Recovery = invoices that needed more than one attempt and ended up paid." + REAL;
    static final String PAYABLES = "Payables = settlement_items net_amount still PENDING (owed to salons), aged by creation date; payouts sent = payout batches PAID, by paid date." + REAL;
    static final String REFUNDS = "Refunds = rows of refunds by creation day; refund rate = refunds / completed sales of the window." + REAL;
    static final String WALLET = "Wallet liability = sum of booqi wallet balances (what booqi owes customers); gift card liability = balance of ACTIVE gift cards." + REAL;
    static final String PROMO = "Promo discount = list price minus price of non-cancelled bookings that used a promo code. Booqi incentives = billing credits + referral rewards applied. Ads = salon_promotions (PAID revenue, FREE_GRANT given away)." + REAL;
    static final String NET = "Net revenue = commission on payments - commission reversed on refunds + paid subscription invoices + paid ads + paid message packs - booqi incentives (billing credits + referral rewards). AZN only." + REAL;
    static final String BREAKDOWN = "Revenue by salon district and category: paid GMV and commission of the window, grouped by the salon's district/category. ARPU = net revenue / live salons now (live count has no history)." + REAL;
    static final String UNIT = "CAC = acquisition spend (kinds ads + outreach of analytics_costs for the months touching the window) / salons approved in the window; null when no cost rows exist. Payback = CAC / monthly net revenue per live salon." + REAL;
    static final String COSTS = "Manual monthly cost table analytics_costs(month, kind, amount, note), written by a full admin (audited).";

    static final String RATINGS = "Visible (not hidden) reviews of real salons by creation date. Review rate = reviews / probable-completed bookings of the window." + REAL;
    static final String REPLIES = "Unanswered = visible reviews without a salon reply. Reply time = replied_at - created_at of replied reviews." + REAL;
    static final String MODERATION = "A report must be resolved within 24 h of creation (Apple rule). Breach = resolved after 24 h, or still open after 24 h. Sources: content_reports, review_reports (CLOSED = resolved), look_reports (resolved_at).";
    static final String BLOCKS = "Customer blocks, active blocklist entries and abuse cases (all-time state plus the window where stated).";
    static final String RISK = "Abuse cases opened per day (the risk queue itself is computed live and keeps no history).";
    static final String SECURITY = "Failed sign-ins (login_attempts), accounts locked right now, password reset requests and admin actions (admin_audit) in the window. No e-mail or IP.";
    static final String RISK_CUSTOMERS = "Customers with at least 3 cancellations or 2 no-shows among bookings of the last 90 days (customer = booking e-mail equals user e-mail). Only a public id and counts are returned.";

    static final String SUPPORT = "Support tickets of real users/salons. Open = NEW, OPEN, WAITING_ON_USER. First reply = first non-internal ADMIN message. SLA = first admin reply within 24 h." + REAL;
    static final String INBOX = "Open items waiting for an admin, per source (support tickets, review reports, content reports, abuse cases, salon leads, android testers, assisted onboarding).";

    static final String GROWTH = "Salon marketing and platform growth numbers from our own tables. Opens, bounces and e-mail clicks need provider webhooks and are not provided." + REAL;
    static final String PRODUCT = "Search, session and feature usage from search_log (30 days kept), funnel_events and product tables." + REAL;
    static final String TECH = "Delivery and server health from notification_log, message_outbox, audit_log (writes only: a lower bound of 5xx), pg_class estimates and releases.";
}
