package com.booksy.support.api;

/** What other modules (and the back-office overview) may ask the support module. */
public interface SupportTicketApi {

    /** Tickets that still need a person: new, or open with the requester having written last. */
    long ticketsNeedingAnswer();
}
