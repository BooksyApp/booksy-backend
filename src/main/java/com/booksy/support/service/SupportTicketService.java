package com.booksy.support.service;

import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.api.BookingRefs;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;
import com.booksy.support.dto.CreateTicketRequest;
import com.booksy.support.dto.GuestTicketRequest;
import com.booksy.support.dto.MessageView;
import com.booksy.support.dto.TicketThread;
import com.booksy.support.dto.TicketView;
import com.booksy.support.model.AuthorType;
import com.booksy.support.model.RequesterType;
import com.booksy.support.model.SupportMessage;
import com.booksy.support.model.SupportTicket;
import com.booksy.support.model.TicketCategory;
import com.booksy.support.model.TicketStatus;
import com.booksy.support.repository.SupportTicketRepository;

/**
 * Tickets from the requester's side: open one, list mine, read one, reply.
 *
 * The rule that matters is who may see a ticket, and it is in {@link #canView}: you see what
 * you opened; a salon owner also sees what their own salon-side people (owner or team)
 * opened. A team member sees only their own, and a customer's ticket is never visible to the
 * salon it mentions.
 */
@Service
@RequiredArgsConstructor
public class SupportTicketService {

    static final int MAX_SUBJECT = 200;
    static final int MAX_BODY = 5000;
    private static final Set<String> LOCALES = Set.of("az", "en", "ru", "pl");

    private final SupportTicketRepository repo;
    private final SupportMailer mailer;
    private final GuestLinks guestLinks;
    private final BookingRefs bookingRefs;
    private final PublicIds publicIds;

    /** Who is asking, resolved once per request from the verified user id. */
    public record Requester(long userId, String email, String name, RequesterType type, Long businessId,
                            List<Long> ownedBusinessIds, String locale) {
    }

    /** Pure visibility rule, kept free of I/O so it can be tested exhaustively. */
    public static boolean canView(Requester who, SupportTicket t) {
        if (t.userId() != null && t.userId() == who.userId()) return true;
        return who.type() == RequesterType.BUSINESS_OWNER
                && t.businessId() != null
                && who.ownedBusinessIds().contains(t.businessId())
                && (t.requesterType() == RequesterType.BUSINESS_OWNER || t.requesterType() == RequesterType.STAFF);
    }

    public Requester requester(long userId) {
        Map<String, Object> u = repo.userRow(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unknown account"));
        String role = String.valueOf(u.get("role"));
        String name = ((str(u.get("first_name")) + " " + str(u.get("last_name"))).trim());
        String locale = normaliseLocale(str(u.get("preferred_locale")));
        String email = String.valueOf(u.get("email"));
        if ("ADMIN".equals(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Use the back office");
        }
        if ("CUSTOMER".equals(role)) {
            return new Requester(userId, email, name, RequesterType.CUSTOMER, null, List.of(), locale);
        }
        List<Long> owned = repo.ownedBusinessIds(userId);
        if (!owned.isEmpty()) {
            Object home = u.get("business_id");
            Long business = home instanceof Number n && owned.contains(n.longValue()) ? n.longValue() : owned.get(0);
            return new Requester(userId, email, name, RequesterType.BUSINESS_OWNER, business, owned, locale);
        }
        List<Long> teams = repo.staffBusinessIds(userId);
        if (!teams.isEmpty()) {
            return new Requester(userId, email, name, RequesterType.STAFF, teams.get(0), List.of(), locale);
        }
        return new Requester(userId, email, name, RequesterType.BUSINESS_OWNER, null, List.of(), locale);
    }

    @Transactional
    public TicketView create(long userId, CreateTicketRequest req) {
        Requester who = requester(userId);
        TicketCategory category = category(req.category());
        String subject = subject(req.subject());
        String body = body(req.message());

        Long bookingId = null;
        Long businessId = who.businessId();
        if (req.bookingRef() != null && !req.bookingRef().isBlank()) {
            bookingId = resolveBooking(who, req.bookingRef());
            if (who.type() == RequesterType.CUSTOMER) {
                businessId = repo.bookingBusiness(bookingId).orElse(null);
            }
        }
        String locale = req.locale() != null && !req.locale().isBlank() ? normaliseLocale(req.locale()) : who.locale();
        SupportTicket t = repo.insert(who.type(), userId, businessId, who.email(), blankToNull(who.name()), category,
                subject, bookingId, locale);
        repo.addMessage(t.id(), AuthorType.USER, userId, who.name(), body, false);
        mailer.created(t, body);
        return view(t);
    }

    @Transactional
    public TicketView createAsGuest(GuestTicketRequest req) {
        // Honeypot: a field no human sees. Answer exactly like success so a bot learns nothing.
        if (req.website() != null && !req.website().isBlank()) {
            return null;
        }
        String email = email(req.email());
        TicketCategory category = category(req.category());
        String subject = subject(req.subject());
        String body = body(req.message());
        String name = req.name() == null ? null : blankToNull(req.name().strip());
        if (name != null && name.length() > 120) name = name.substring(0, 120);
        SupportTicket t = repo.insert(RequesterType.GUEST, null, null, email, name, category, subject, null,
                normaliseLocale(req.locale()));
        repo.addMessage(t.id(), AuthorType.USER, null, name, body, false);
        mailer.created(t, body);
        return view(t);
    }

    public List<TicketView> list(long userId) {
        Requester who = requester(userId);
        return repo.listVisible(userId, who.ownedBusinessIds()).stream().map(this::view).toList();
    }

    public TicketThread get(long userId, String ref) {
        Requester who = requester(userId);
        SupportTicket t = visibleTicket(who, ref);
        return thread(t);
    }

    @Transactional
    public TicketThread reply(long userId, String ref, String text) {
        Requester who = requester(userId);
        SupportTicket t = visibleTicket(who, ref);
        appendUserMessage(t, userId, who.name(), body(text));
        return thread(repo.findById(t.id()).orElseThrow());
    }

    // ----- guest, by signed link -----

    public TicketThread guestGet(String ref, String token) {
        return thread(guestTicket(ref, token));
    }

    @Transactional
    public TicketThread guestReply(String ref, String token, String text) {
        SupportTicket t = guestTicket(ref, token);
        appendUserMessage(t, null, t.name(), body(text));
        return thread(repo.findById(t.id()).orElseThrow());
    }

    private SupportTicket guestTicket(String ref, String token) {
        SupportTicket t = repo.findByRef(ref).orElse(null);
        // Same answer for "no such ticket" and "wrong signature": the link is the proof.
        if (t == null || !guestLinks.valid(t, token)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Ticket not found");
        }
        return t;
    }

    private void appendUserMessage(SupportTicket t, Long authorId, String authorName, String body) {
        if (t.status() == TicketStatus.CLOSED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This ticket is closed. Please open a new one.");
        }
        repo.addMessage(t.id(), AuthorType.USER, authorId, authorName, body, false);
        // A reply to a resolved or waiting ticket puts it back in front of ops.
        TicketStatus next = t.status() == TicketStatus.NEW ? TicketStatus.NEW : TicketStatus.OPEN;
        repo.touch(t.id(), AuthorType.USER, next);
    }

    private SupportTicket visibleTicket(Requester who, String ref) {
        SupportTicket t = repo.findByRef(ref).orElse(null);
        // 404, not 403: whether someone else's ticket exists is not for this caller to learn.
        if (t == null || !canView(who, t)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Ticket not found");
        }
        return t;
    }

    private Long resolveBooking(Requester who, String ref) {
        Long id = bookingRefs.resolveOrNull(ref.trim());
        boolean ok = id != null && (who.type() == RequesterType.CUSTOMER
                ? repo.bookingBusinessForClient(id, who.email()).isPresent()
                : repo.bookingBusiness(id).filter(b -> who.ownedBusinessIds().contains(b)
                        || (who.businessId() != null && who.businessId().equals(b))).isPresent());
        if (!ok) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This booking does not belong to you");
        return id;
    }

    private TicketThread thread(SupportTicket t) {
        List<MessageView> msgs = repo.messages(t.id(), false).stream().map(SupportTicketService::messageView).toList();
        return new TicketThread(view(t), msgs);
    }

    TicketView view(SupportTicket t) {
        return new TicketView(t.ref(), t.requesterType().name(), t.category().name(), t.subject(), t.status().name(),
                t.name(), t.email(), bookingRef(t.relatedBookingId()), publicId(PublicIdKind.BUSINESS, t.businessId()),
                t.createdAt(), t.updatedAt(), t.lastMessageAt(), t.resolvedAt());
    }

    /** UUID phase 2: responses carry the public id, never the internal one. */
    java.util.UUID publicId(PublicIdKind kind, Long id) {
        if (id == null) return null;
        try {
            return publicIds.toPublic(kind, id);
        } catch (RuntimeException gone) {   // row deleted since: show nothing rather than fail the ticket
            return null;
        }
    }

    String bookingRef(Long bookingId) {
        if (bookingId == null) return null;
        try {
            return String.valueOf(bookingRefs.publicIdOf(bookingId));
        } catch (RuntimeException e) {
            return null;
        }
    }

    static MessageView messageView(SupportMessage m) {
        return new MessageView(m.publicId(), m.authorType().name(), m.authorType() == AuthorType.ADMIN ? "Booqi" : m.authorName(),
                m.body(), m.internal(), m.createdAt());
    }

    // ----- input hygiene -----

    static TicketCategory category(String raw) {
        try {
            return TicketCategory.valueOf(raw == null ? "" : raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown category");
        }
    }

    static String subject(String raw) {
        String s = raw == null ? "" : raw.strip().replaceAll("\\s+", " ");
        if (s.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Subject is required");
        return s.length() > MAX_SUBJECT ? s.substring(0, MAX_SUBJECT) : s;
    }

    static String body(String raw) {
        String s = raw == null ? "" : raw.strip();
        if (s.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Message is required");
        if (s.length() > MAX_BODY) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Message is too long");
        return s;
    }

    static String email(String raw) {
        String s = raw == null ? "" : raw.strip();
        if (s.length() > 254 || !s.matches("^[^@\\s<>\",;]+@[^@\\s<>\",;]+\\.[^@\\s<>\",;]+$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A valid email is required");
        }
        return s;
    }

    static String normaliseLocale(String raw) {
        if (raw == null) return "en";
        String l = raw.trim().toLowerCase();
        if (l.length() > 2) l = l.substring(0, 2);
        return LOCALES.contains(l) ? l : "en";
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
