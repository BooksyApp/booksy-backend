package com.booksy.notification.api;

import java.util.List;

/**
 * Messages the platform sends on its own behalf, rather than a salon's.
 *
 * Booking mail belongs to a booking and carries a salon's name. This is the other kind:
 * an outage notice, a policy change, a campaign to salons that signed up and stalled.
 * Separate contract because the two have different senders, different opt-outs, and
 * different consequences when they go wrong.
 */
public interface PlatformMessageApi {

    /**
     * One email to many people, recorded in the notification log like everything else so
     * a broadcast that failed halfway is visible afterwards.
     *
     * @return how many were queued
     */
    int broadcastEmail(List<String> recipientEmails, String subject, String body);

    /**
     * Same, for promotional mail: each message carries a signed one-click unsubscribe link
     * that withdraws {@code unsubscribeConsentType} (marketing_email or owner_tips).
     * A null type sends a plain service message with no link.
     */
    default int broadcastEmail(List<String> recipientEmails, String subject, String body,
                               String unsubscribeConsentType) {
        return broadcastEmail(recipientEmails, subject, body);
    }

    /**
     * The password-reset email, written by the notification module in the account's own
     * language (saved language, else its salon's country default, else English).
     *
     * @return true when it was queued
     */
    boolean sendPasswordReset(String email, String link, long ttlMinutes);

    /**
     * A six-digit email code: {@code purpose} SIGNUP_VERIFY (prove the address after sign-up) or
     * PASSWORD_RESET (the in-app reset). In the account's language; the code is in the subject.
     *
     * @return true when it was queued
     */
    boolean sendEmailCode(String email, String code, String purpose, long ttlMinutes);

    /** A salon's invitation to a new team member, in the member's (or the salon country's) language. */
    boolean sendStaffInvite(String email, String staffName, String salonName, Long businessId, String link, long ttlDays);

    /**
     * LR-16: the salon owner's onboarding email, in the owner's language. {@code reminder}
     * false = the welcome right after sign-up, true = "customers still cannot book you" 72 h
     * later. {@code missing} are SalonReadiness keys (category, services, staff, hours,
     * onlineBooking) still to do; the email lists them with a link to the salon panel.
     *
     * @return true when it was queued
     */
    boolean sendSalonOnboarding(String ownerEmail, Long businessId, String salonName, boolean reminder,
                                List<String> missing);

    /**
     * FG-W5-03: the owner's daily list of products at or below their low-stock level, in the
     * owner's language. The caller sends it only when the list is not empty.
     *
     * @return true when it was queued
     */
    boolean sendLowStockDigest(String ownerEmail, Long businessId, String salonName, List<String> products);

    /**
     * Founder rule 2026-12-02: booqi approved (or turned down) a new salon. Approved: a sign-in button into
     * booqi Business. Rejected: the reason and how to reach us. In the owner's language (Azerbaijani when unknown).
     *
     * @return true when it was queued
     */
    default boolean sendBusinessApprovalDecision(String ownerEmail, Long businessId, String salonName, boolean approved,
                                                 String reason) {
        return false;
    }

    /**
     * Assisted onboarding: booqi's team built this salon for its owner; one button sets the password and opens it.
     * Azerbaijani unless the owner has another language. {@code needsName}: the salon still has a placeholder name the owner should replace. {@code link} carries the single-use token.
     *
     * @return true when it was queued
     */
    default boolean sendAssistedSalonInvite(String ownerEmail, String ownerName, Long businessId, String salonName,
                                            String link, long ttlDays, boolean needsName) {
        return false;
    }

    /**
     * Assisted onboarding for an owner who already has a booqi account: "your salon is ready, sign in" with a button
     * to the salon app's sign-in. No password link and no token. Azerbaijani unless the account has another language.
     *
     * @return true when it was queued
     */
    default boolean sendAssistedSalonReadyExisting(String ownerEmail, String ownerName, Long businessId, String salonName,
                                                   String signInLink) {
        return false;
    }

    /**
     * Assisted onboarding: the team closed the invite and tells the owner in a short plain-text note whose wording the admin
     * saw (and may have edited) first. Plain text only, standard booqi sender, to {@code ownerEmail} only.
     *
     * @return true when it was queued
     */
    default boolean sendAssistedSalonInviteCancelled(String ownerEmail, Long businessId, String subject, String text) {
        return false;
    }

    /**
     * Back-office alert for the founder: a short plain-text mail (no template, no personal data of customers beyond
     * what the caller put in the text). Never carries a password or token.
     *
     * @return true when it was queued
     */
    default boolean sendOpsAlert(String to, String subject, String text) {
        return false;
    }

    /**
     * Android closed test: "ready for Android" with the opt-in or install link. Azerbaijani unless the account has another language.
     *
     * @return true when it was queued
     */
    default boolean sendAndroidTesterReady(String email, String name, String link) {
        return false;
    }

    /**
     * A salon added this person as a client: invitation to register as a booqi customer, with the register link and
     * the customer iOS / Android app links. Transactional (always EMAIL). Azerbaijani unless the address has a language.
     *
     * @return true when it was queued
     */
    default boolean sendClientInvite(String email, String clientName, String salonName, Long businessId) {
        return false;
    }

    /**
     * FG-W4-04: "you have a new message". Names the sender and links to the conversation; never quotes
     * the text. {@code toSalon} picks the salon's inbox link, otherwise the customer's message page.
     * The caller limits this to once per 15 minutes per conversation side.
     *
     * @return true when it was queued
     */
    boolean sendNewMessage(String email, Long businessId, String senderName, boolean toSalon, String conversationId);

    /**
     * Native push for a new chat message from the salon to the customer, on every message (the e-mail
     * above is throttled, a push is not). Title is the salon's name, body the text trimmed to ~120 chars.
     * Honours the customer's MESSAGES push switch. No-op by default.
     */
    default void pushNewMessageToCustomer(String email, Long businessId, String salonName, String conversationId, String text) {
    }

    /**
     * One recipient of a salon's marketing campaign: the salon's own subject and words in
     * booqi's layout, with the reason and the opt-out link in the footer.
     */
    boolean sendSalonCampaign(String email, Long businessId, String salonName, String subject, String body);

    /**
     * One text message. False when SMS is not set up (notification.sms.enabled and the
     * Twilio credentials), so a caller can record "not sent" instead of pretending.
     */
    boolean sendSms(String phone, String body);

    /**
     * A campaign text for a salon, through the chosen SMS provider: the salon's prepaid SMS balance is
     * debited per segment, a number that replied STOP is skipped.
     *
     * @return SENT, OPTED_OUT, NO_BALANCE, NOT_CONFIGURED, INVALID_PHONE or FAILED
     */
    String sendCampaignSms(long businessId, String phone, String body);

    /**
     * A push to every device registered to these accounts, addressed by email because
     * that is what {@code device_tokens} is keyed by. Silently does nothing for an account
     * with no device: a customer who has never opened the app is not an error.
     *
     * @return how many devices were pushed to
     */
    int broadcastPush(List<String> ownerEmails, String title, String body);

    /**
     * FG-W6-05: a gift card bought online, to the recipient the buyer named, in {@code locale}
     * (az, en or ru; the salon country's language when blank). Carries the code and, when the buyer
     * wrote one, their message.
     *
     * @return true when it was queued
     */
    boolean sendGiftCardReceived(String recipientEmail, Long businessId, String salonName, String recipientName,
                                 String buyerName, String message, java.math.BigDecimal amount, String currency,
                                 String code, String locale);

    /** FG-W6-09: "we got your order", with the items and the total, once the payment has landed. */
    boolean sendShopOrderPaid(String email, Long businessId, String salonName, String orderRef, List<String> lines,
                              java.math.BigDecimal total, String currency, String locale);

    /** FG-W6-09: "your order is ready for pick-up". */
    boolean sendShopOrderReady(String email, Long businessId, String salonName, String orderRef, String locale);
}
