package com.booksy.messaging.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.api.BookingEligibilityApi;
import com.booksy.messaging.dto.MessagingDto.AdminReportView;
import com.booksy.messaging.dto.MessagingDto.ConversationSummary;
import com.booksy.messaging.dto.MessagingDto.ConversationThread;
import com.booksy.messaging.dto.MessagingDto.MessageView;
import com.booksy.messaging.dto.MessagingDto.ReportCreated;
import com.booksy.messaging.dto.MessagingDto.SalonConversationSummary;
import com.booksy.messaging.dto.MessagingDto.SalonConversationThread;
import com.booksy.messaging.repository.MessagingRepository;
import com.booksy.messaging.repository.MessagingRepository.MessageRow;
import com.booksy.messaging.repository.MessagingRepository.Thread;
import com.booksy.moderation.api.CustomerBlocksApi;
import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.notification.api.SalonPushApi;

/**
 * Two-way messaging between one customer and one salon (FG-W4-04).
 *
 * Who may see a thread is decided by the caller's id (customer) or the path's salon id (salon),
 * and both are part of the lookup itself, so another person's thread is "not found", never
 * "forbidden". The salon side is additionally gated by the CLIENTS_VIEW team permission at the
 * controller edge.
 */
@Service
@RequiredArgsConstructor
public class MessagingService {

    static final int MAX_BODY = 1000;
    static final int MAX_REASON = 500;
    /** Messages per user per rolling hour, across all their threads. */
    static final int HOURLY_LIMIT = 30;

    private final MessagingRepository repo;
    private final BookingEligibilityApi eligibility;
    private final PlatformMessageApi notifications;
    private final SalonPushApi salonPush;
    private final MessageEvents events;
    /** Salons the customer blocked: hidden from their inbox, cannot message them (Guideline 1.2). */
    private final CustomerBlocksApi blocks;

    // ----- customer side -----

    /** "Salona yaz": the thread is created on first use and returned on every later one. */
    @Transactional
    public ConversationThread open(long userId, long businessId) {
        requireCustomer(userId);
        repo.business(businessId).orElseThrow(() -> notFound("Salon not found"));
        Thread t = repo.ensureThread(businessId, userId);
        return customerThread(t, userId);
    }

    public List<ConversationSummary> customerList(long userId) {
        requireCustomer(userId);
        CustomerBlocksApi.Blocks blocked = blocks.forUser(userId);
        List<ConversationSummary> out = new ArrayList<>();
        for (Map<String, Object> r : repo.customerConversations(userId)) {
            if (blocked.salon(longOf(r.get("business_id")))) continue;
            out.add(new ConversationSummary(uuid(r.get("public_id")), str(r.get("salon_name")),
                    intOf(r.get("unread")), time(r.get("last_message_at"))));
        }
        return out;
    }

    public int customerUnread(long userId) {
        requireCustomer(userId);
        CustomerBlocksApi.Blocks blocked = blocks.forUser(userId);
        if (blocked.salons().isEmpty()) return repo.customerUnreadTotal(userId);
        int total = 0;
        for (Map<String, Object> r : repo.customerConversations(userId)) {
            if (!blocked.salon(longOf(r.get("business_id")))) total += intOf(r.get("unread"));
        }
        return total;
    }

    /** Marks one of the caller's own conversations read (404 for anyone else's), without loading it. */
    @Transactional
    public void customerMarkRead(long userId, UUID conversationId) {
        Thread t = repo.customerThread(userId, conversationId).orElseThrow(() -> notFound("Conversation not found"));
        repo.markRead(t.id(), MessagingRepository.SIDE_CUSTOMER);
    }

    @Transactional
    public void customerMarkAllRead(long userId) {
        requireCustomer(userId);
        repo.markAllCustomerRead(userId);
    }

    @Transactional
    public ConversationThread customerGet(long userId, UUID conversationId) {
        Thread t = repo.customerThread(userId, conversationId).orElseThrow(() -> notFound("Conversation not found"));
        repo.markRead(t.id(), MessagingRepository.SIDE_CUSTOMER);
        return customerThread(t, userId);
    }

    @Transactional
    public MessageView customerSend(long userId, UUID conversationId, String raw) {
        Thread t = repo.customerThread(userId, conversationId).orElseThrow(() -> notFound("Conversation not found"));
        String body = body(raw);
        Map<String, Object> me = requireCustomer(userId);
        if (eligibility.clientBlocked(t.businessId(), str(me.get("email")))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This salon is not taking messages from you");
        }
        if (blocks.salonBlocked(userId, t.businessId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You blocked this salon. Unblock it to send a message.");
        }
        enforceRate(userId);
        MessageRow m = repo.insertMessage(t.id(), t.businessId(), MessagingRepository.SIDE_CUSTOMER, userId, body);
        repo.noteSent(t.id(), MessagingRepository.SIDE_CUSTOMER);
        alertSalon(t, name(me), body);
        MessageView v = view(m);
        events.publish(t.businessId(), t.customerUserId(), t.publicId(), v);
        return v;
    }

    @Transactional
    public ReportCreated customerReport(long userId, UUID conversationId, String reason) {
        Thread t = repo.customerThread(userId, conversationId).orElseThrow(() -> notFound("Conversation not found"));
        return new ReportCreated(repo.insertReport(t.id(), t.businessId(), MessagingRepository.SIDE_CUSTOMER,
                userId, reasonText(reason)));
    }

    // ----- salon side (the caller has CLIENTS_VIEW for this salon; checked by the filter and TeamPermissions) -----

    public List<SalonConversationSummary> salonList(long businessId) {
        List<SalonConversationSummary> out = new ArrayList<>();
        for (Map<String, Object> r : repo.salonConversations(businessId)) {
            String name = (str(r.get("first_name")) + " " + str(r.get("last_name"))).trim();
            out.add(new SalonConversationSummary(uuid(r.get("public_id")), name, str(r.get("email")),
                    intOf(r.get("unread")), time(r.get("last_message_at"))));
        }
        return out;
    }

    @Transactional
    public SalonConversationThread salonGet(long businessId, UUID conversationId) {
        Thread t = repo.salonThread(businessId, conversationId).orElseThrow(() -> notFound("Conversation not found"));
        repo.markRead(t.id(), MessagingRepository.SIDE_SALON);
        return salonThread(t);
    }

    @Transactional
    public MessageView salonSend(long businessId, long staffUserId, UUID conversationId, String raw) {
        Thread t = repo.salonThread(businessId, conversationId).orElseThrow(() -> notFound("Conversation not found"));
        String body = body(raw);
        if (blocks.salonBlocked(t.customerUserId(), businessId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This customer is not receiving messages from the salon");
        }
        enforceRate(staffUserId);
        MessageRow m = repo.insertMessage(t.id(), businessId, MessagingRepository.SIDE_SALON, staffUserId, body);
        repo.noteSent(t.id(), MessagingRepository.SIDE_SALON);
        alertCustomer(t, body);
        MessageView v = view(m);
        events.publish(t.businessId(), t.customerUserId(), t.publicId(), v);
        return v;
    }

    @Transactional
    public ReportCreated salonReport(long businessId, long staffUserId, UUID conversationId, String reason) {
        Thread t = repo.salonThread(businessId, conversationId).orElseThrow(() -> notFound("Conversation not found"));
        return new ReportCreated(repo.insertReport(t.id(), businessId, MessagingRepository.SIDE_SALON,
                staffUserId, reasonText(reason)));
    }

    // ----- back office (read-only) -----

    public List<AdminReportView> adminReports(int limit) {
        int cap = Math.max(1, Math.min(limit, 200));
        List<AdminReportView> out = new ArrayList<>();
        for (Map<String, Object> r : repo.reports(cap)) {
            out.add(new AdminReportView(uuid(r.get("public_id")), uuid(r.get("conversation_id")),
                    str(r.get("salon_name")), str(r.get("reporter_side")), str(r.get("reason")),
                    time(r.get("created_at"))));
        }
        return out;
    }

    // ----- helpers -----

    private void alertSalon(Thread t, String customerName, String text) {
        // Push on every message (a phone buzz per message is what a chat is); the e-mail below stays throttled.
        salonPush.newChatMessage(t.businessId(), customerName, text, t.publicId().toString());
        Map<String, Object> salon = repo.business(t.businessId()).orElse(null);
        if (salon == null) return;
        String ownerEmail = str(salon.get("owner_email"));
        if (ownerEmail.isBlank() || !repo.claimAlert(t.id(), MessagingRepository.SIDE_SALON)) return;
        notifications.sendNewMessage(ownerEmail, t.businessId(), customerName, true, t.publicId().toString());
    }

    private void alertCustomer(Thread t, String text) {
        Map<String, Object> customer = repo.user(t.customerUserId()).orElse(null);
        Map<String, Object> salon = repo.business(t.businessId()).orElse(null);
        if (customer == null || salon == null) return;
        String email = str(customer.get("email"));
        notifications.pushNewMessageToCustomer(email, t.businessId(), str(salon.get("name")), t.publicId().toString(), text);
        if (email.isBlank() || !repo.claimAlert(t.id(), MessagingRepository.SIDE_CUSTOMER)) return;
        notifications.sendNewMessage(email, t.businessId(), str(salon.get("name")), false, t.publicId().toString());
    }

    private ConversationThread customerThread(Thread t, long userId) {
        Map<String, Object> me = requireCustomer(userId);
        Map<String, Object> salon = repo.business(t.businessId()).orElseThrow(() -> notFound("Salon not found"));
        boolean blockedByMe = blocks.salonBlocked(userId, t.businessId());
        boolean canSend = !blockedByMe && !eligibility.clientBlocked(t.businessId(), str(me.get("email")));
        Object salonId = salon.get("public_id");
        return new ConversationThread(t.publicId(), str(salon.get("name")), canSend, messages(t.id()),
                salonId == null ? null : uuid(salonId), blockedByMe);
    }

    private SalonConversationThread salonThread(Thread t) {
        Map<String, Object> customer = repo.user(t.customerUserId()).orElseThrow(() -> notFound("Customer not found"));
        return new SalonConversationThread(t.publicId(), name(customer), str(customer.get("email")), messages(t.id()));
    }

    private List<MessageView> messages(long threadId) {
        return repo.messages(threadId).stream().map(MessagingService::view).toList();
    }

    private static MessageView view(MessageRow m) {
        return new MessageView(m.publicId(), MessagingRepository.SIDE_SALON.equals(m.senderSide()), m.body(), m.createdAt());
    }

    private Map<String, Object> requireCustomer(long userId) {
        Map<String, Object> u = repo.user(userId).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unknown account"));
        if ("ADMIN".equals(str(u.get("role")))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Use the back office");
        }
        return u;
    }

    /** Per-user hourly limit, counted from the message log itself so it needs no extra store. */
    private void enforceRate(long userId) {
        if (repo.messagesSentSince(userId, 1) >= HOURLY_LIMIT) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "You have sent too many messages. Try again later.");
        }
    }

    /** Plain text, trimmed, 1 to 1000 characters; control characters (except line breaks) are dropped. */
    public static String body(String raw) {
        if (raw == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A message is required");
        String s = raw.replaceAll("[\\p{Cc}&&[^\\n\\r\\t]]", "").strip();
        if (s.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A message is required");
        if (s.length() > MAX_BODY) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A message can be at most 1000 characters");
        }
        return s;
    }

    private static String reasonText(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.strip();
        return s.length() > MAX_REASON ? s.substring(0, MAX_REASON) : s;
    }

    private static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }

    private static String name(Map<String, Object> u) {
        return (str(u.get("first_name")) + " " + str(u.get("last_name"))).trim();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static long longOf(Object o) {
        return o instanceof Number n ? n.longValue() : -1L;
    }

    private static int intOf(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }

    private static UUID uuid(Object o) {
        return o instanceof UUID u ? u : UUID.fromString(String.valueOf(o));
    }

    private static LocalDateTime time(Object o) {
        return o instanceof LocalDateTime t ? t : null;
    }
}
