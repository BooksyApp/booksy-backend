package com.booksy.booking.dto;

import jakarta.validation.constraints.Size;

/**
 * #72: typed body for {@code POST /api/clients/business/{businessId}}, replacing the
 * raw {@code Map<String,Object>}. {@code firstName} is still required (a blank one is
 * a 400 in the service); the {@code @Size} caps mirror the {@code clients} column
 * widths (an over-long value used to surface as a 500 from Postgres, now a 400).
 */
public record ClientCreateRequest(
        @Size(max = 100) String firstName,
        @Size(max = 100) String lastName,
        @Size(max = 255) String email,
        @Size(max = 50) String phone,
        /**
         * #55: same defect as StaffCreateRequest.inviteAndCreateAccount — ClientsPage has
         * always sent this flag and the record had no field for it, so the confirm dialog
         * promised an invitation that was never created.
         */
        Boolean sendInvitation,
        /**
         * #47: GDPR consent. The columns have existed since V1 and the frontend types
         * declared them, but no request could ever carry a value, so both stayed NULL for
         * every client — the notification module had no consent data to honour and there
         * was no way to record an opt-in or an opt-out.
         */
        Boolean allowMarketingEmails,
        Boolean allowSmsNotifications,
        /**
         * Invite the client to register as a booqi customer (email with sign-up + customer app links).
         * Only applies when {@code email} is set; null means true, send {@code false} to opt out.
         */
        Boolean sendInvite
) {
}
