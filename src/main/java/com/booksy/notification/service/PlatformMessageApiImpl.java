package com.booksy.notification.service;

import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.notification.api.PlatformMessageApi;

/**
 * Platform broadcasts, through the same log and the same senders as everything else.
 *
 * Each recipient gets its own {@code notification_log} row before anything is sent, so a
 * broadcast that dies halfway leaves a record of exactly who was reached — which is the
 * first question asked when one goes wrong, and the one an in-memory loop cannot answer.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlatformMessageApiImpl implements PlatformMessageApi {

    private final JdbcTemplate jdbc;
    private final NotificationSender sender;
    private final PushNotificationSender pushSender;
    private final CustomerPush customerPush;
    private final SmsNotificationSender smsSender;
    private final EmailTemplateService templates;
    private final com.booksy.platform.consent.UnsubscribeLinks unsubscribeLinks;
    private final MailBudgetService budget;
    private final com.booksy.notification.channel.SmsGateway smsGateway;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CustomerNotificationPrefs customerPrefs;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationChannelPolicy policy;

    private boolean customerOff(String email, String type) {
        return customerPrefs != null && !customerPrefs.allows(email, type, "email");
    }

    @Override
    public int broadcastEmail(List<String> recipientEmails, String subject, String body) {
        // Support replies and the like: one-to-one, transactional, never held back by the marketing budget.
        return send(recipientEmails, subject, body, null, "SUPPORT_REPLY", false);
    }

    @Override
    public int broadcastEmail(List<String> recipientEmails, String subject, String body, String unsubscribeType) {
        return send(recipientEmails, subject, body, unsubscribeType, "PLATFORM_BROADCAST", true);
    }

    /** Marketing broadcasts stop at the marketing share of the daily budget; the rest is not queued. */
    private int send(List<String> recipientEmails, String subject, String body, String unsubscribeType,
                     String logType, boolean marketing) {
        if (recipientEmails == null || recipientEmails.isEmpty()) return 0;
        int queued = 0;
        int allowance = marketing ? budget.marketingRemainingToday() : Integer.MAX_VALUE;
        if (marketing && allowance < recipientEmails.size()) {
            log.warn("Broadcast trimmed to the marketing email budget: {} of {} recipients", allowance, recipientEmails.size());
        }
        for (String email : recipientEmails) {
            if (queued >= allowance) break;
            if (email == null || email.isBlank() || email.contains("@booqi.invalid")) continue;
            try {
                // Laid out now, with the footer in this recipient's language; text stays as written.
                String packed;
                try {
                    String link = unsubscribeType == null ? null : unsubscribeLinks.url(email, unsubscribeType);
                    EmailTemplateService.Rendered r = templates.renderPlain(email.trim(), subject, body, link);
                    packed = com.booksy.notification.email.EmailEnvelope.pack(r.text(), r.html(), null);
                } catch (Exception ex) {
                    packed = body;
                }
                Long id = jdbc.queryForObject(
                        "INSERT INTO notification_log (recipient_email, type, status, subject, body) "
                        + "VALUES (?, ?, 'PENDING', ?, ?) RETURNING id",
                        Long.class, email.trim(), logType, subject, packed);
                if (id != null) {
                    deliverAfterCommit(id);
                    queued++;
                }
            } catch (Exception e) {
                // One bad address must not stop the other four thousand.
                log.warn("Could not queue broadcast to {}: {}", com.booksy.platform.LogMask.email(email), e.toString());
            }
        }
        return queued;
    }

    @Override
    public boolean sendPasswordReset(String email, String link, long ttlMinutes) {
        if (!deliverable(email)) return false;
        return queue(email, "PASSWORD_RESET", () -> templates.renderPasswordReset(email.trim(), link, ttlMinutes));
    }

    @Override
    public boolean sendEmailCode(String email, String code, String purpose, long ttlMinutes) {
        if (!deliverable(email)) return false;
        String type = "PASSWORD_RESET".equals(purpose) ? "PASSWORD_RESET_CODE" : "EMAIL_VERIFY_CODE";
        return queue(email, type, () -> templates.renderEmailCode(email.trim(), code, purpose, ttlMinutes));
    }

    @Override
    public boolean sendStaffInvite(String email, String staffName, String salonName, Long businessId,
                                   String link, long ttlDays) {
        if (!deliverable(email)) return false;
        return queue(email, "STAFF_INVITE",
                () -> templates.renderStaffInvite(email.trim(), staffName, salonName, businessId, link, ttlDays));
    }

    @Override
    public boolean sendSalonOnboarding(String ownerEmail, Long businessId, String salonName, boolean reminder,
                                       List<String> missing) {
        if (!deliverable(ownerEmail)) return false;
        return queue(ownerEmail, reminder ? "SALON_NOT_LIVE_REMINDER" : "SALON_WELCOME",
                () -> templates.renderSalonOnboarding(ownerEmail.trim(), businessId, salonName, reminder, missing));
    }

    @Override
    public boolean sendBusinessApprovalDecision(String ownerEmail, Long businessId, String salonName, boolean approved,
                                                String reason) {
        if (!deliverable(ownerEmail)) return false;
        return queue(ownerEmail, approved ? "SALON_APPROVED" : "SALON_REJECTED",
                () -> templates.renderBusinessApproval(ownerEmail.trim(), businessId, salonName, approved, reason));
    }

    @Override
    public boolean sendAssistedSalonInvite(String ownerEmail, String ownerName, Long businessId, String salonName,
                                           String link, long ttlDays, boolean needsName) {
        if (!deliverable(ownerEmail)) return false;
        return queue(ownerEmail, "ASSISTED_SALON_INVITE",
                () -> templates.renderAssistedSalonInvite(ownerEmail.trim(), ownerName, businessId, salonName, link, ttlDays, needsName));
    }

    @Override
    public boolean sendAssistedSalonReadyExisting(String ownerEmail, String ownerName, Long businessId, String salonName,
                                                  String signInLink) {
        if (!deliverable(ownerEmail)) return false;
        return queue(ownerEmail, "ASSISTED_SALON_READY",
                () -> templates.renderAssistedSalonReadyExisting(ownerEmail.trim(), ownerName, businessId, salonName, signInLink));
    }

    @Override
    public boolean sendAssistedSalonInviteCancelled(String ownerEmail, Long businessId, String subject, String text) {
        if (!deliverable(ownerEmail) || subject == null || subject.isBlank() || text == null || text.isBlank()) return false;
        return queue(ownerEmail, "ASSISTED_SALON_CANCELLED", () -> new EmailTemplateService.Rendered(subject, text, null, null));
    }

    @Override
    public boolean sendClientInvite(String email, String clientName, String salonName, Long businessId) {
        if (!deliverable(email)) return false;
        return queue(email, "CLIENT_INVITE",
                () -> templates.renderClientInvite(email.trim(), clientName, salonName, businessId));
    }

    @Override
    public boolean sendOpsAlert(String to, String subject, String text) {
        if (!deliverable(to)) return false;
        return queue(to, "OPS_ALERT", () -> new EmailTemplateService.Rendered(subject, text, null, null));
    }

    @Override
    public boolean sendAndroidTesterReady(String email, String name, String link) {
        if (!deliverable(email)) return false;
        return queue(email, "ANDROID_TESTER_READY", () -> templates.renderAndroidTesterReady(email.trim(), name, link));
    }

    @Override
    public boolean sendLowStockDigest(String ownerEmail, Long businessId, String salonName, List<String> products) {
        if (!deliverable(ownerEmail) || products == null || products.isEmpty()) return false;
        return queue(ownerEmail, "LOW_STOCK_DIGEST",
                () -> templates.renderLowStockDigest(ownerEmail.trim(), businessId, salonName, products));
    }

    @Override
    public boolean sendGiftCardReceived(String recipientEmail, Long businessId, String salonName, String recipientName,
                                        String buyerName, String message, java.math.BigDecimal amount, String currency,
                                        String code, String locale) {
        if (!deliverable(recipientEmail)) return false;
        customerPush.giftCardReceived(recipientEmail.trim(), businessId, salonName, buyerName);
        return queue(recipientEmail, "GIFT_CARD_RECEIVED", () -> templates.renderGiftCardReceived(recipientEmail.trim(),
                businessId, salonName, recipientName, buyerName, message, amount, currency, code, locale));
    }

    @Override
    public boolean sendShopOrderPaid(String email, Long businessId, String salonName, String orderRef,
                                     List<String> lines, java.math.BigDecimal total, String currency, String locale) {
        if (!deliverable(email)) return false;
        return queue(email, "SHOP_ORDER_PAID", () -> templates.renderShopOrderPaid(email.trim(), businessId, salonName,
                orderRef, lines, total, currency, locale));
    }

    @Override
    public boolean sendShopOrderReady(String email, Long businessId, String salonName, String orderRef, String locale) {
        if (!deliverable(email)) return false;
        customerPush.shopOrderReady(email.trim(), businessId, salonName);
        return queue(email, "SHOP_ORDER_READY",
                () -> templates.renderShopOrderReady(email.trim(), businessId, salonName, orderRef, locale));
    }

    @Override
    public void pushNewMessageToCustomer(String email, Long businessId, String salonName, String conversationId, String text) {
        if (!deliverable(email)) return;
        customerPush.newMessage(email.trim(), businessId, salonName, conversationId, text);   // honours the push switch itself
    }

    @Override
    public boolean sendNewMessage(String email, Long businessId, String senderName, boolean toSalon, String conversationId) {
        if (!deliverable(email)) return false;
        if (!toSalon && customerOff(email, "MESSAGES")) return false;   // the customer's own switch
        return queue(email, "NEW_MESSAGE",
                () -> templates.renderNewMessage(email.trim(), businessId, senderName, toSalon, conversationId));
    }

    @Override
    public boolean sendSalonCampaign(String email, Long businessId, String salonName, String subject, String body) {
        if (!deliverable(email)) return false;
        if (customerOff(email, "SALON_NEWS")) return false;
        return queue(email, "MARKETING_CAMPAIGN",
                () -> templates.renderSalonCampaign(email.trim(), businessId, salonName, subject, body));
    }

    /**
     * The async sender reads the row on another thread and connection. Called inside the
     * caller's transaction (a staff invite, a broadcast), that read ran before the commit,
     * found nothing and gave up, so the mail waited for the 5-minute PENDING sweep. Hand it
     * over once the row is committed; outside a transaction send straight away.
     */
    private void deliverAfterCommit(Long id) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            sender.deliver(id);
                        }
                    });
        } else {
            sender.deliver(id);
        }
    }

    private static boolean deliverable(String email) {
        return email != null && !email.isBlank() && !email.contains("@booqi.invalid");
    }

    /** One rendered email: logged (text + HTML in the body column), then handed to the sender. */
    private boolean queue(String email, String type,
                          java.util.function.Supplier<EmailTemplateService.Rendered> render) {
        try {
            EmailTemplateService.Rendered r = render.get();
            Long id = jdbc.queryForObject(
                    "INSERT INTO notification_log (recipient_email, type, status, subject, body) "
                    + "VALUES (?, ?, 'PENDING', ?, ?) RETURNING id",
                    Long.class, email.trim(), type, r.subject(),
                    com.booksy.notification.email.EmailEnvelope.pack(r.text(), r.html(), r.ics()));
            if (id == null) return false;
            deliverAfterCommit(id);
            return true;
        } catch (Exception e) {
            log.warn("Could not queue {} email to {}: {}", type, com.booksy.platform.LogMask.email(email), e.toString());
            return false;
        }
    }

    @Override
    public String sendCampaignSms(long businessId, String phone, String body) {
        return smsGateway.send(businessId, "CAMPAIGN", phone, body, null).outcome().name();
    }

    @Override
    public boolean sendSms(String phone, String body) {
        if (phone == null || phone.isBlank() || !smsSender.isConfigured()) return false;
        if (policy != null && !policy.platformAllows(NotificationChannelPolicy.Channel.SMS)) return false;   // SMS is off until the admin enables it
        smsSender.send(phone.trim(), body);
        return true;
    }

    @Override
    public int broadcastPush(List<String> ownerEmails, String title, String body) {
        if (ownerEmails == null || ownerEmails.isEmpty()) return 0;
        int pushed = 0;
        for (String ownerEmail : ownerEmails) {
            if (ownerEmail == null || ownerEmail.isBlank()) continue;
            List<String> tokens;
            try {
                tokens = jdbc.queryForList(
                        "SELECT token FROM device_tokens WHERE LOWER(owner_email) = LOWER(?) AND active AND (app IS NULL OR app <> 'CUSTOMER')",
                        String.class, ownerEmail.trim());
            } catch (Exception e) {
                log.warn("Could not read device tokens for {}: {}", com.booksy.platform.LogMask.email(ownerEmail), e.toString());
                continue;
            }
            for (String token : tokens) {
                pushSender.send(token, title, body);
                pushed++;
            }
        }
        return pushed;
    }
}
