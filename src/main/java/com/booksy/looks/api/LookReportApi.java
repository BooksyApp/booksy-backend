package com.booksy.looks.api;

import java.util.UUID;

/** Lets the moderation module put a customer's report on the looks moderation queue as well. */
public interface LookReportApi {

    /** Records the report on the look (one per customer per look). Unknown or non-public look: no-op. */
    void report(long userId, UUID lookPublicId, String reason);
}
