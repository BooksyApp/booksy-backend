package com.booksy.notification.api;

/**
 * The platform's daily email budget (the free Brevo tier allows ~300 a day). Transactional
 * mail (confirmations, reminders, password reset, salon alerts) is never limited here;
 * marketing mail (salon campaigns, admin broadcasts) may use only a share of the day.
 */
public interface MailBudgetApi {

    /** How many more marketing emails may be queued today (never negative). */
    int marketingRemainingToday();

    /** Most campaign emails one salon may send in a day. */
    int campaignCapPerSalonPerDay();
}
