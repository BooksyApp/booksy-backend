package com.booksy.moderation.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.looks.api.LookReportApi;
import com.booksy.moderation.api.CustomerBlocksApi;
import com.booksy.moderation.repository.ModerationRepository;
import com.booksy.notification.api.PlatformMessageApi;

/**
 * Reports and blocks for user-generated content (App Store Guideline 1.2).
 *
 * A report names a target by the public id the app saw; the target is looked up so a report on
 * something that does not exist (or on another customer's conversation) is a 404. Every new
 * report mails the ops inbox so a person sees it within the day; the back office works the queue
 * at /api/admin/content-reports.
 *
 * A block hides the author's content for this customer only: a salon's looks, stories and chat,
 * or another customer's reviews. A blocked salon cannot message the customer.
 */
@Service
@Slf4j
public class ModerationService implements CustomerBlocksApi {

    public static final Set<String> TARGETS = Set.of("LOOK", "STORY", "REVIEW", "CONVERSATION", "SALON");
    static final int MAX_NOTE = 500;
    /** Reports per customer per rolling hour. Generous for a real person, a wall for a script. */
    static final int HOURLY_LIMIT = 20;

    private final ModerationRepository repo;
    private final LookReportApi lookReports;
    private final PlatformMessageApi mail;
    private final String opsEmail;

    public ModerationService(ModerationRepository repo, LookReportApi lookReports, PlatformMessageApi mail,
            @Value("${moderation.ops-email:${support.ops-email:}}") String opsEmail) {
        this.repo = repo;
        this.lookReports = lookReports;
        this.mail = mail;
        this.opsEmail = opsEmail;
    }

    // ---------------------------------------------------------------- CustomerBlocksApi

    @Override
    public Blocks forUser(long userId) {
        Set<Long> salons = new HashSet<>();
        Set<Long> users = new HashSet<>();
        for (Map<String, Object> r : repo.blockTargets(userId)) {
            long id = ((Number) r.get("target_id")).longValue();
            if (ModerationRepository.SALON.equals(r.get("target_type"))) salons.add(id);
            else users.add(id);
        }
        return salons.isEmpty() && users.isEmpty() ? Blocks.NONE : new Blocks(Set.copyOf(salons), Set.copyOf(users));
    }

    @Override
    public Blocks forPrincipal(String principal) {
        if (principal == null || principal.isBlank() || "anonymousUser".equals(principal)) return Blocks.NONE;
        return repo.userIdByEmail(principal).map(this::forUser).orElse(Blocks.NONE);
    }

    @Override
    public boolean salonBlocked(long userId, long businessId) {
        return repo.salonBlocked(userId, businessId);
    }

    // ---------------------------------------------------------------- customer: reports

    public record ReportCreated(UUID id) {}

    public ReportCreated report(long userId, String rawType, String rawTarget, String rawReason, String rawNote) {
        String type = upper(rawType);
        if (!TARGETS.contains(type)) throw bad("targetType must be one of " + TARGETS);
        String reason = reason(rawReason);
        String note = note(rawNote);
        UUID target = uuid(rawTarget);
        if (repo.reportsSince(userId, 1) >= HOURLY_LIMIT) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many reports. Try again later.");
        }
        Long businessId;
        Long author = null;
        switch (type) {
            case "LOOK" -> businessId = repo.lookBusiness(target).orElseThrow(() -> notFound("Look not found"));
            case "STORY" -> businessId = repo.storyBusiness(target).orElseThrow(() -> notFound("Story not found"));
            case "SALON" -> businessId = repo.businessByPublicId(target).orElseThrow(() -> notFound("Salon not found"));
            case "CONVERSATION" -> businessId = repo.threadBusiness(userId, target).orElseThrow(() -> notFound("Conversation not found"));
            default -> {
                Map<String, Object> r = repo.review(target).orElseThrow(() -> notFound("Review not found"));
                businessId = longOf(r.get("business_id"));
                author = longOf(r.get("user_id"));
            }
        }
        UUID id = repo.upsertReport(userId, type, target.toString(), businessId, author, reason, note);
        if ("LOOK".equals(type)) {
            // Also on the looks moderation queue, where the admin can hide it in one tap.
            lookReports.report(userId, target, reason + (note == null ? "" : ": " + note));
        }
        alertOps(id, type, target, reason, note, businessId);
        return new ReportCreated(id);
    }

    private void alertOps(UUID id, String type, UUID target, String reason, String note, Long businessId) {
        if (opsEmail == null || opsEmail.isBlank()) {
            log.warn("Content report {} ({} {}) saved but no ops e-mail is configured (MODERATION_OPS_EMAIL / SUPPORT_OPS_EMAIL)",
                    id, type, reason);
            return;
        }
        String salon = businessId == null ? "-" : repo.businessName(businessId).orElse("-");
        String subject = "[booqi] Content report: " + type + " / " + reason;
        String body = "A customer reported content in the app. Review within 24 hours (App Store Guideline 1.2).\n\n"
                + "Report: " + id + "\nType: " + type + "\nTarget: " + target + "\nSalon: " + salon
                + "\nReason: " + reason + "\nNote: " + (note == null ? "-" : note)
                + "\n\nQueue: back office > Content reports (/api/admin/content-reports)";
        try {
            mail.broadcastEmail(List.of(opsEmail), subject, body);
        } catch (Exception e) {
            log.warn("Content report {} ops e-mail failed: {}", id, e.toString());
        }
    }

    // ---------------------------------------------------------------- customer: blocks

    public record BlockView(UUID id, String targetType, String salonId, String name, LocalDateTime createdAt) {}

    public List<BlockView> blocks(long userId) {
        List<BlockView> out = new ArrayList<>();
        for (Map<String, Object> r : repo.blockList(userId)) {
            boolean salon = ModerationRepository.SALON.equals(r.get("target_type"));
            String name = salon ? str(r.get("salon_name")) : authorName(str(r.get("first_name")), str(r.get("last_name")));
            Object sid = r.get("salon_id");
            out.add(new BlockView((UUID) r.get("public_id"), salon ? ModerationRepository.SALON : ModerationRepository.USER,
                    salon && sid != null ? sid.toString() : null, name, time(r.get("created_at"))));
        }
        return out;
    }

    /**
     * Blocks a salon ({@code SALON}, target = the salon's public id) or the author of a review
     * ({@code USER}, target = the review's public id; the author's account id never leaves the server).
     */
    public BlockView block(long userId, String rawType, String rawTarget) {
        String type = upper(rawType);
        UUID target = uuid(rawTarget);
        if (ModerationRepository.SALON.equals(type)) {
            long businessId = repo.businessByPublicId(target).orElseThrow(() -> notFound("Salon not found"));
            UUID id = repo.insertBlock(userId, ModerationRepository.SALON, businessId);
            return new BlockView(id, type, target.toString(), repo.businessName(businessId).orElse(""), LocalDateTime.now());
        }
        if (ModerationRepository.USER.equals(type) || "REVIEW".equals(type)) {
            Map<String, Object> r = repo.review(target).orElseThrow(() -> notFound("Review not found"));
            Long author = longOf(r.get("user_id"));
            if (author == null) throw notFound("This review has no author to hide");
            if (author == userId) throw bad("You cannot hide your own reviews");
            UUID id = repo.insertBlock(userId, ModerationRepository.USER, author);
            return new BlockView(id, ModerationRepository.USER, null, null, LocalDateTime.now());
        }
        throw bad("targetType must be SALON or USER");
    }

    public void unblock(long userId, String rawId) {
        if (repo.deleteBlock(userId, uuid(rawId)) == 0) throw notFound("Block not found");
    }

    /** Unblock by the salon's public id (the salon page's "Bloku aç"). */
    public void unblockSalon(long userId, String rawSalonId) {
        repo.businessByPublicId(uuid(rawSalonId)).ifPresent(b -> repo.deleteSalonBlock(userId, b));
    }

    public long userId(String principal) {
        return repo.userIdByEmail(principal)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required"));
    }

    // ---------------------------------------------------------------- back office

    public List<Map<String, Object>> adminReports(String rawStatus, int limit) {
        String status = rawStatus == null || rawStatus.isBlank() ? "OPEN" : upper(rawStatus);
        if (!Set.of("OPEN", "CLOSED", "ALL").contains(status)) throw bad("status must be OPEN, CLOSED or ALL");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : repo.adminReports(status, Math.max(1, Math.min(limit, 500)))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", String.valueOf(r.get("public_id")));
            m.put("targetType", r.get("target_type"));
            m.put("targetId", r.get("target_ref"));
            m.put("reason", r.get("reason"));
            m.put("note", r.get("note"));
            m.put("status", r.get("status"));
            m.put("salonId", r.get("salon_id") == null ? null : String.valueOf(r.get("salon_id")));
            m.put("salonName", r.get("salon_name"));
            m.put("reporterEmail", r.get("reporter_email"));
            m.put("authorEmail", r.get("author_email"));
            m.put("authorName", r.get("author_first_name"));
            m.put("resolution", r.get("resolution"));
            m.put("resolvedBy", r.get("resolved_by"));
            m.put("resolvedAt", str(r.get("resolved_at")));
            m.put("createdAt", str(r.get("created_at")));
            out.add(m);
        }
        return out;
    }

    public long openReports() {
        return repo.openCount();
    }

    public void close(String rawId, String adminEmail, String resolution) {
        String text = resolution == null || resolution.isBlank() ? null : clip(resolution.strip(), MAX_NOTE);
        if (repo.close(uuid(rawId), adminEmail, text) == 0) throw notFound("Open report not found");
    }

    // ---------------------------------------------------------------- helpers

    /** App reason codes; "offensive" and "misleading" are accepted as the app words for ABUSE and FAKE. */
    static String reason(String raw) {
        String r = upper(raw);
        return switch (r) {
            case "SPAM" -> "SPAM";
            case "ABUSE", "OFFENSIVE", "ABUSIVE", "HARASSMENT" -> "ABUSE";
            case "NUDITY", "SEXUAL" -> "NUDITY";
            case "FAKE", "MISLEADING" -> "FAKE";
            case "OTHER" -> "OTHER";
            default -> throw bad("reason must be SPAM, ABUSE, NUDITY, FAKE or OTHER");
        };
    }

    static String note(String raw) {
        if (raw == null) return null;
        String s = raw.replaceAll("[\\p{Cc}&&[^\\n]]", "").strip();
        return s.isEmpty() ? null : clip(s, MAX_NOTE);
    }

    static String authorName(String first, String last) {
        String f = first == null ? "" : first.strip();
        String l = last == null ? "" : last.strip();
        String n = (f + (l.isEmpty() ? "" : " " + l.substring(0, 1).toUpperCase(Locale.ROOT) + ".")).strip();
        return n.isEmpty() ? null : n;
    }

    private static String clip(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static String upper(String s) {
        return s == null ? "" : s.strip().toUpperCase(Locale.ROOT);
    }

    private static UUID uuid(String raw) {
        try {
            return UUID.fromString(raw == null ? "" : raw.strip());
        } catch (IllegalArgumentException e) {
            throw notFound("Not found");
        }
    }

    private static Long longOf(Object o) {
        return o instanceof Number n ? n.longValue() : null;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static LocalDateTime time(Object o) {
        if (o instanceof LocalDateTime t) return t;
        if (o instanceof java.sql.Timestamp ts) return ts.toLocalDateTime();
        return null;
    }

    private static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }

    private static ResponseStatusException notFound(String m) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, m);
    }
}
