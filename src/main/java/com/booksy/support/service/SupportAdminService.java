package com.booksy.support.service;

import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.support.api.SupportTicketApi;
import com.booksy.support.dto.AdminTicketList;
import com.booksy.support.dto.AdminTicketThread;
import com.booksy.support.dto.AdminTicketView;
import com.booksy.support.dto.MessageView;
import com.booksy.support.model.AuthorType;
import com.booksy.support.model.SupportTicket;
import com.booksy.support.model.TicketPriority;
import com.booksy.support.model.TicketStatus;
import com.booksy.support.repository.SupportTicketRepository;

/** Tickets from ops' side. Every change leaves an {@code admin_audit} row. */
@Service
@RequiredArgsConstructor
@Slf4j
public class SupportAdminService implements SupportTicketApi {

    private final SupportTicketRepository repo;
    private final SupportTicketService tickets;
    private final SupportMailer mailer;

    public AdminTicketList list(String status, String category, String requesterType, String priority,
                                String assignee, String q) {
        return list(status, category, requesterType, priority, assignee, q, null);
    }

    public AdminTicketList list(String status, String category, String requesterType, String priority,
                                String assignee, String q, Long businessId) {
        List<AdminTicketView> rows = repo.search(status, category, requesterType, priority, assignee, q, businessId).stream()
                .map(this::view).toList();
        return new AdminTicketList(rows, repo.counts());
    }

    public AdminTicketThread detail(String ref) {
        SupportTicket t = find(ref);
        List<MessageView> msgs = repo.messages(t.id(), true).stream().map(SupportTicketService::messageView).toList();
        return new AdminTicketThread(view(t), msgs);
    }

    /**
     * A public reply (emailed to the requester, ticket moves to waiting-on-user unless a status
     * is given) or an internal note (nobody is told, nothing else changes).
     */
    @Transactional
    public AdminTicketThread reply(String actor, String ref, String text, boolean internal, String statusRaw) {
        SupportTicket t = find(ref);
        String body = SupportTicketService.body(text);
        repo.addMessage(t.id(), AuthorType.ADMIN, null, actor, body, internal);
        if (internal) {
            audit(actor, "support.note", t.ref(), null);
            return detail(ref);
        }
        TicketStatus next = statusRaw != null && !statusRaw.isBlank() ? status(statusRaw)
                : (t.status() == TicketStatus.RESOLVED || t.status() == TicketStatus.CLOSED
                        ? t.status() : TicketStatus.WAITING_ON_USER);
        repo.touch(t.id(), AuthorType.ADMIN, next);
        SupportTicket after = repo.findById(t.id()).orElseThrow();
        audit(actor, "support.reply", t.ref(), next.name());
        mailer.adminReplied(after, body);
        return detail(ref);
    }

    @Transactional
    public AdminTicketThread update(String actor, String ref, String statusRaw, String priorityRaw, String assignee) {
        SupportTicket t = find(ref);
        TicketStatus status = statusRaw == null || statusRaw.isBlank() ? t.status() : status(statusRaw);
        TicketPriority priority = priorityRaw == null || priorityRaw.isBlank() ? t.priority() : priority(priorityRaw);
        String who = assignee == null ? t.assignee() : (assignee.isBlank() ? null : assignee.strip());
        repo.update(t.id(), status, priority, who);
        StringBuilder what = new StringBuilder();
        if (status != t.status()) what.append("status ").append(t.status()).append("->").append(status).append("; ");
        if (priority != t.priority()) what.append("priority ").append(t.priority()).append("->").append(priority).append("; ");
        if (!java.util.Objects.equals(who, t.assignee())) what.append("assignee ").append(who).append("; ");
        if (what.length() > 0) audit(actor, "support.update", t.ref(), what.toString().strip());
        if (status == TicketStatus.RESOLVED && t.status() != TicketStatus.RESOLVED) {
            mailer.resolved(repo.findById(t.id()).orElseThrow());
        }
        return detail(ref);
    }

    @Override
    public long ticketsNeedingAnswer() {
        return repo.needingAnswer();
    }

    /**
     * Counters for the ops overview and the Analitika wall: needingAnswer, open, and the first-reply numbers of tickets
     * created in the window (range 1|7|30 days ending today in Baku, default 7; from/to override). Minutes have one decimal,
     * null when no ticket in the window has been answered yet.
     */
    public java.util.Map<String, Object> summary(Integer range, java.time.LocalDate from, java.time.LocalDate to, boolean includeTest) {
        java.time.ZoneId baku = java.time.ZoneId.of("Asia/Baku");
        java.time.LocalDate end = to == null ? java.time.LocalDate.now(baku) : to;
        java.time.LocalDate start;
        if (from != null) {
            start = from;
        } else {
            int days = range == null ? 7 : range;
            if (days != 1 && days != 7 && days != 30) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tarix aralığı yanlışdır: range 1, 7 və ya 30 olmalıdır");
            }
            start = end.minusDays(days - 1L);
        }
        if (start.isAfter(end) || start.plusDays(400).isBefore(end)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tarix aralığı yanlışdır");
        }
        java.sql.Timestamp a = java.sql.Timestamp.valueOf(start.atStartOfDay(baku).withZoneSameInstant(java.time.ZoneOffset.UTC).toLocalDateTime());
        java.sql.Timestamp b = java.sql.Timestamp.valueOf(end.plusDays(1).atStartOfDay(baku).withZoneSameInstant(java.time.ZoneOffset.UTC).toLocalDateTime());
        java.util.List<FirstReplyStats.Ticket> rows = new java.util.ArrayList<>();
        for (java.time.Instant[] r : repo.firstReplies(a, b, includeTest)) {
            // timestamps are UTC wall times
            rows.add(new FirstReplyStats.Ticket(utc(r[0]), r[1] == null ? null : utc(r[1])));
        }
        FirstReplyStats.Result st = FirstReplyStats.of(rows, java.time.Instant.now());
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("needingAnswer", repo.needingAnswer());
        out.put("open", repo.openCount());
        out.put("avgFirstReplyMinutes", st.averageMinutes());
        out.put("medianFirstReplyMinutes", st.medianMinutes());
        out.put("slaBreachedInRange", st.breached());
        out.put("slaHours", FirstReplyStats.SLA_HOURS);
        out.put("ticketsInRange", st.total());
        out.put("answeredInRange", st.answered());
        out.put("from", start.toString());
        out.put("to", end.toString());
        return out;
    }

    /** A java.sql.Timestamp of a UTC wall-clock column read in the JVM zone, back to the instant it names. */
    private static java.time.Instant utc(java.time.Instant jvmInstant) {
        java.time.LocalDateTime wall = java.time.LocalDateTime.ofInstant(jvmInstant, java.time.ZoneId.systemDefault());
        return wall.toInstant(java.time.ZoneOffset.UTC);
    }

    private SupportTicket find(String ref) {
        return repo.findByRef(ref).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such ticket"));
    }

    private AdminTicketView view(SupportTicket t) {
        return new AdminTicketView(t.ref(), t.requesterType().name(), tickets.publicId(PublicIdKind.USER, t.userId()),
                tickets.publicId(PublicIdKind.BUSINESS, t.businessId()),
                repo.businessName(t.businessId()).orElse(null), t.email(), t.name(), t.category().name(), t.subject(),
                t.status().name(), t.priority().name(), t.assignee(), tickets.bookingRef(t.relatedBookingId()),
                t.locale(), t.lastAuthorType().name(), repo.messageCount(t.id()),
                t.lastMessageAt(), t.createdAt(), t.updatedAt(), t.resolvedAt());
    }

    private static TicketStatus status(String raw) {
        try {
            return TicketStatus.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown status");
        }
    }

    private static TicketPriority priority(String raw) {
        try {
            return TicketPriority.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown priority");
        }
    }

    /** Never lets a failed audit write fail the action it records. */
    private void audit(String actor, String action, String ref, String detail) {
        try {
            repo.audit(actor, action, ref, detail);
        } catch (Exception e) {
            log.warn("Could not write audit row for {} {}: {}", action, ref, e.toString());
        }
    }
}
