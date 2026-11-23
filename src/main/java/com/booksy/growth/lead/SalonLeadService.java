package com.booksy.growth.lead;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * The "first 20 salons" inbox. Public submit: honeypot, per-IP hourly cap, phone/email checks, one lead per
 * email (a repeat refreshes it; within 24 h it is silent, later it tells the team again). Emails go out
 * asynchronously and a failure never reaches the caller.
 */
@Service
@Slf4j
public class SalonLeadService {

    public static final Set<String> STATUSES = Set.of("NEW", "CONTACTED", "DEMO_SCHEDULED", "ACTIVE", "DECLINED");
    private static final Set<String> LOCALES = Set.of("az", "en", "ru");
    private static final Duration DEDUPE_WINDOW = Duration.ofHours(24);

    private final SalonLeadRepository repo;
    private final SalonLeadMailer mailer;
    private final int maxPerHour;
    private final String ipPepper;
    private final Cache<String, AtomicInteger> perIp = Caffeine.newBuilder()
            .maximumSize(50_000).expireAfterWrite(Duration.ofHours(1)).build();

    public SalonLeadService(SalonLeadRepository repo, SalonLeadMailer mailer,
                            @Value("${booqi.leads.max-per-hour-per-ip:5}") int maxPerHour,
                            @Value("${booqi.leads.ip-pepper:booqi-leads}") String ipPepper) {
        this.repo = repo;
        this.mailer = mailer;
        this.maxPerHour = maxPerHour;
        this.ipPepper = ipPepper;
    }

    /** @return true when stored or refreshed; false when silently dropped (honeypot). */
    public boolean submit(SalonInterestRequest req, String ip, String platform) {
        if (req.website() != null && !req.website().isBlank()) return false;
        String ipHash = hash(ip);
        if (perIp.get(ipHash, k -> new AtomicInteger()).incrementAndGet() > maxPerHour) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many requests, try again later");
        }
        String phone = normalisePhone(req.phone());
        String locale = locale(req.locale());
        var existing = repo.findByEmail(req.email().strip());
        if (existing.isPresent()) {
            SalonLead e = existing.get();
            boolean fresh = e.lastSubmittedAt() != null && Instant.now().isBefore(e.lastSubmittedAt().plus(DEDUPE_WINDOW));
            repo.touch(e.id(), req, phone, locale);
            if (!fresh) mailer.notifyTeam(repo.findByPublicId(e.publicId()).orElse(e));
            return true;
        }
        SalonLead lead = repo.insert(req, phone, locale, platform, ipHash);
        mailer.notifyTeam(lead);
        mailer.autoReply(lead);
        return true;
    }

    /** 0XX XXX XX XX or +994 XX XXX XX XX (spaces, dashes, brackets ignored) -> +994XXXXXXXXX. */
    static String normalisePhone(String raw) {
        String s = raw == null ? "" : raw.replaceAll("[\\s\\-()]", "");
        if (s.matches("^\\+994\\d{9}$")) return s;
        if (s.matches("^0\\d{9}$")) return "+994" + s.substring(1);
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "phone: Use the format 050 123 45 67 or +994 50 123 45 67");
    }

    static String locale(String raw) {
        String l = raw == null ? "az" : raw.trim().toLowerCase();
        if (l.length() > 2) l = l.substring(0, 2);
        return LOCALES.contains(l) ? l : "az";
    }

    private String hash(String ip) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest((ipPepper + "|" + ip).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (Exception e) {
            return "na";
        }
    }

    // ----- admin -----

    public record Page(List<SalonLead> items, long total, long newCount, int page, int size) {}

    public Page list(String status, String q, Integer page) {
        if (status != null && !status.isBlank() && !STATUSES.contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown status");
        }
        int size = 25;
        int p = page == null || page < 0 ? 0 : page;
        return new Page(repo.search(status, q, size, p * size), repo.count(status, q), repo.countNew(), p, size);
    }

    public long countNew() {
        return repo.countNew();
    }

    public SalonLead get(UUID id) {
        return repo.findByPublicId(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lead not found"));
    }

    public SalonLead update(UUID id, String status, String adminNotes, boolean notesGiven) {
        SalonLead l = get(id);
        if (status != null && !STATUSES.contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown status");
        }
        if (notesGiven && adminNotes != null && adminNotes.length() > 5000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Notes are too long");
        }
        repo.update(l.id(), status, adminNotes, notesGiven);
        return get(id);
    }

    private final java.util.concurrent.atomic.AtomicLong lastTest = new java.util.concurrent.atomic.AtomicLong();

    /** FULL-only (AdminAccess); one test per 30 seconds. */
    public String sendTestEmail() {
        long now = System.currentTimeMillis();
        long prev = lastTest.get();
        if (now - prev < 30_000 || !lastTest.compareAndSet(prev, now)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Wait 30 seconds between test emails");
        }
        return mailer.sendTest();
    }

    public void sendFollowUp(UUID id, String subject, String body) {
        SalonLead l = get(id);
        if (subject == null || subject.isBlank() || subject.length() > 200 || body == null || body.isBlank() || body.length() > 5000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Subject (<=200) and body (<=5000) are required");
        }
        mailer.followUp(l, subject.strip(), body.strip());
        if ("NEW".equals(l.status())) repo.update(l.id(), "CONTACTED", null, false);
    }
}
