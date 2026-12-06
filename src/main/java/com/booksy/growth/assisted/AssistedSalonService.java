package com.booksy.growth.assisted;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.api.SalonSlugs;
import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.platform.audit.AuditLogService;
import com.booksy.platform.security.PasswordSetListener;

/**
 * Assisted onboarding: the team builds a salon for an owner (account without a password, an APPROVED salon with a
 * public page, services, hours, the owner as first team member) and mails a single-use link; setting a password
 * through it (or any password reset) is the claim.
 *
 * <p>The link's token is a normal {@code password_reset_tokens} row so the existing set-password endpoint and
 * its guards are reused as they are; {@code assisted_salons} keeps who created the salon, the token hash (to retire it
 * on resend or revoke) and the claimed / revoked stamps. Until claimed the salon is visible but closed to online
 * booking, and the owner account is unusable (random password hash).
 */
@Service
public class AssistedSalonService implements PasswordSetListener {

    private static final Logger log = LoggerFactory.getLogger(AssistedSalonService.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$");
    private static final List<String> DAYS = List.of("MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY");
    private static final Set<String> PRICE_TYPES = Set.of("FIXED", "FROM", "RANGE");
    static final String REVOKED_REASON = "Assisted invite revoked";
    static final int MAX_SERVICES = 40;
    public static final int CREATES_PER_HOUR = 30;
    static final int MAX_INVITES = 10;
    static final long RESEND_COOLDOWN_SECONDS = 60;

    public record ServiceInput(String name, Integer durationMin, BigDecimal price, String priceType, BigDecimal priceMax,
                               String category) {}

    public record HourInput(String day, Boolean open, String start, String end) {}

    public record CreateRequest(String salonName, String ownerName, String ownerEmail, String phone, String district,
                                String address, String serviceTemplate, List<ServiceInput> services,
                                List<HourInput> hours, Double latitude, Double longitude) {
        /** Without a map pin (kept so older callers and tests compile unchanged). */
        public CreateRequest(String salonName, String ownerName, String ownerEmail, String phone, String district,
                             String address, String serviceTemplate, List<ServiceInput> services, List<HourInput> hours) {
            this(salonName, ownerName, ownerEmail, phone, district, address, serviceTemplate, services, hours, null, null);
        }
    }

    /** Generous Azerbaijan box: a pin outside it is almost certainly a typo or a swapped lat/lng. */
    static final double AZ_LAT_MIN = 38.0, AZ_LAT_MAX = 42.0, AZ_LON_MIN = 44.0, AZ_LON_MAX = 51.5;

    /** Both-or-none, finite, within the world range and the Azerbaijan box; returns {lat, lng} or null for no pin. */
    static double[] validatePin(Double lat, Double lng) {
        if (lat == null && lng == null) return null;
        if (lat == null || lng == null) throw bad("Enlik və uzunluq birlikdə göndərilməlidir");
        if (lat.isNaN() || lng.isNaN() || lat.isInfinite() || lng.isInfinite()
                || lat < -90 || lat > 90 || lng < -180 || lng > 180) {
            throw bad("Koordinatlar düzgün deyil");
        }
        if (lat < AZ_LAT_MIN || lat > AZ_LAT_MAX || lng < AZ_LON_MIN || lng > AZ_LON_MAX) {
            throw bad("Nöqtə Azərbaycan hüdudlarından kənardadır");
        }
        return new double[] {lat, lng};
    }

    private static final String LIST_SQL = "SELECT a.business_id AS id, b.name AS salon_name, b.public_code, b.district, b.phone, b.latitude, b.longitude, "
            + "a.owner_name, a.owner_email, a.service_template, a.created_by_email, a.created_at, a.invite_sent_at, "
            + "a.invite_count, a.invite_queued, (a.needs_name AND b.name = a.placeholder_name) AS needs_name_now, a.token_expires_at, a.claimed_at, a.revoked_at, "
            + "(SELECT COUNT(*) FROM services s WHERE s.business_id = b.id) AS service_count, "
            + "a.existing_account, "
            + "CASE WHEN a.claimed_at IS NOT NULL THEN 'claimed' WHEN a.revoked_at IS NOT NULL THEN 'revoked' "
            + "WHEN a.existing_account THEN 'invited' "
            + "WHEN a.token_expires_at IS NULL OR a.token_expires_at < ? THEN 'expired' ELSE 'invited' END AS status "
            + "FROM assisted_salons a JOIN businesses b ON b.id = a.business_id ";

    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final PlatformMessageApi messages;
    private final AuditLogService audit;
    private final SalonSlugs slugs;

    /** The transactional proxy of this bean, so each row of a bulk create commits on its own. */
    private AssistedSalonService self;

    @org.springframework.beans.factory.annotation.Autowired
    void setSelf(@org.springframework.context.annotation.Lazy AssistedSalonService self) {
        this.self = self;
    }

    /** Optional so a bare service (tests) still builds. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.growth.api.AndroidTesterApi androidTesters;

    @Value("${app.hub-url:https://business.getbooqi.tech}")
    private String hubUrl;

    @Value("${assisted.invite.ttl-days:7}")
    private int ttlDays;

    public AssistedSalonService(JdbcTemplate jdbc, PasswordEncoder encoder, PlatformMessageApi messages,
                                AuditLogService audit, SalonSlugs slugs) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.messages = messages;
        this.audit = audit;
        this.slugs = slugs;
    }

    // ------------------------------------------------------------------ create

    @Transactional
    public Map<String, Object> create(CreateRequest req, String actorEmail, Long actorUserId) {
        if (req == null) throw bad("Sorğu boşdur");
        // The owner's email is the only required field; a name for the salon and the owner come from it when missing.
        String email = req.ownerEmail() == null ? "" : req.ownerEmail().trim().toLowerCase(Locale.ROOT);
        if (!EMAIL.matcher(email).matches() || email.length() > 255) throw bad("Sahibinin e-poçtu düzgün deyil");
        String words = nameFromEmail(email);
        String salon = clean(req.salonName(), 255);
        boolean needsName = salon == null;
        if (needsName) salon = "Salon " + words;
        String ownerName = clean(req.ownerName(), 200);
        if (ownerName == null) ownerName = words;
        String phone = com.booksy.platform.identity.IdentityNormalizer.phone(clean(req.phone(), 50));
        String district = clean(req.district(), 100);
        String address = clean(req.address(), 300);
        List<ServicesRow> services = resolveServices(req);
        List<HourRow> hours = resolveHours(req.hours());
        double[] pin = validatePin(req.latitude(), req.longitude());   // no geocoding: no pin given means none stored

        // Throttle: a runaway script or a slip cannot mint hundreds of accounts and mails.
        Integer recent = jdbc.queryForObject("SELECT COUNT(*) FROM assisted_salons WHERE created_by_user_id IS NOT DISTINCT FROM ? "
                + "AND created_at > ?", Integer.class, actorUserId, Timestamp.valueOf(LocalDateTime.now().minusHours(1)));
        if (recent != null && recent >= CREATES_PER_HOUR) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Saatda ən çox " + CREATES_PER_HOUR + " salon yaratmaq olar");
        }

        // MULTI-ROLE: an address that already has a live booqi account (a customer, or a team member) gets the salon
        // attached to THAT account: the owner signs in with their own password and nothing is reset. A closed or
        // back-office account is still refused, and a brand-new address creates the account as before.
        List<Map<String, Object>> found = jdbc.queryForList(
                "SELECT id, role, is_active, deleted_at, first_name, last_name FROM users WHERE LOWER(email) = ?", email);
        boolean existingAccount = !found.isEmpty();
        long ownerId;
        if (existingAccount) {
            Map<String, Object> u = found.get(0);
            if (u.get("deleted_at") != null || !Boolean.TRUE.equals(u.get("is_active")) || "ADMIN".equals(u.get("role"))) {
                throw exists(email);
            }
            ownerId = ((Number) u.get("id")).longValue();
            Integer already = jdbc.queryForObject("SELECT COUNT(*) FROM assisted_salons WHERE owner_user_id = ?", Integer.class, ownerId);
            if (already != null && already > 0) throw exists(email);
            if (req.ownerName() == null || req.ownerName().isBlank()) {
                String known = ((u.get("first_name") == null ? "" : u.get("first_name") + " ")
                        + (u.get("last_name") == null ? "" : u.get("last_name"))).trim();
                if (!known.isEmpty()) ownerName = known;
            }
        } else {
            if (phone != null) {
                Integer phoneTaken = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE phone = ?", Integer.class, phone);
                if (phoneTaken != null && phoneTaken > 0) throw com.booksy.platform.identity.IdentityNormalizer.phoneTaken();
            }
            String[] parts = ownerName.split("\\s+", 2);
            try {
                ownerId = jdbc.queryForObject("INSERT INTO users (email, password_hash, first_name, last_name, phone, role, is_active, "
                        + "email_verified, preferred_locale) VALUES (?, ?, ?, ?, ?, 'BUSINESS_OWNER', TRUE, FALSE, 'az') RETURNING id",
                        Long.class, email, encoder.encode(randomToken()), parts[0], parts.length > 1 ? parts[1] : null, phone);
            } catch (DuplicateKeyException race) {
                if (String.valueOf(race.getMostSpecificCause().getMessage()).contains("uq_users_phone")) {
                    throw com.booksy.platform.identity.IdentityNormalizer.phoneTaken();
                }
                throw exists(email);
            }
        }

        String addressText = address != null ? address : district;
        if (addressText != null && !addressText.contains(",")) addressText = addressText + ", Bakı";
        long bid = jdbc.queryForObject("INSERT INTO businesses (name, owner_id, status, address, district, phone, category, latitude, longitude, "
                + "country_code, currency, timezone, onboarding_step, onboarding_completed, approval_status, approved_at, "
                + "approved_by, approval_mail_queued_at, online_booking_enabled) "
                + "VALUES (?, ?, 'ACTIVE', ?, ?, ?, ?, ?, ?, 'AZ', 'AZN', 'Asia/Baku', 'DONE', TRUE, 'APPROVED', now(), ?, now(), FALSE) "
                + "RETURNING id", Long.class, salon, ownerId, addressText, district, phone, categoryOf(req.serviceTemplate()),
                pin == null ? null : pin[0], pin == null ? null : pin[1],
                "assisted:" + actorEmail);
        com.booksy.platform.category.BusinessCategoryLinks.linkPrimaryByName(jdbc, bid, categoryOf(req.serviceTemplate()));
        jdbc.update("UPDATE users SET business_id = ? WHERE id = ? AND (business_id IS NULL OR ?)", bid, ownerId, !existingAccount);

        long staffId = jdbc.queryForObject("INSERT INTO staff (business_id, name, email, phone, position, role, user_id, is_active, visible) "
                + "VALUES (?, ?, ?, ?, 'Sahib', 'OWNER', ?, TRUE, FALSE) RETURNING id", Long.class, bid, ownerName, email, phone, ownerId);

        for (HourRow h : hours) {
            jdbc.update("INSERT INTO business_hours (business_id, day_of_week, start_time, end_time, is_enabled) VALUES (?,?,?,?,?)",
                    bid, h.day, h.start, h.end, h.open);
            jdbc.update("INSERT INTO staff_working_hours (staff_id, day_of_week, start_time, end_time, is_working) VALUES (?,?,?,?,?)",
                    staffId, h.day, h.start, h.end, h.open);
        }

        Map<String, Long> categories = new LinkedHashMap<>();
        for (ServicesRow s : services) {
            Long cat = categories.computeIfAbsent(s.category, c -> jdbc.queryForObject(
                    "INSERT INTO categories (business_id, name) VALUES (?, ?) RETURNING id", Long.class, bid, c));
            long sid = jdbc.queryForObject("INSERT INTO services (business_id, category_id, name, duration, price, price_max, price_type, "
                    + "is_active, is_visible) VALUES (?,?,?,?,?,?,?,TRUE,TRUE) RETURNING id", Long.class,
                    bid, cat, s.name, s.durationMin, s.price, s.priceMax, s.priceType);
            jdbc.update("INSERT INTO service_staff_assignments (service_id, staff_id) VALUES (?, ?)", sid, staffId);
        }

        jdbc.update("INSERT INTO assisted_salons (business_id, owner_user_id, owner_email, owner_name, service_template, "
                + "created_by_user_id, created_by_email, needs_name, placeholder_name, existing_account) VALUES (?,?,?,?,?,?,?,?,?,?)", bid, ownerId, email, ownerName,
                req.serviceTemplate() == null || req.serviceTemplate().isBlank() ? "custom" : req.serviceTemplate().trim().toLowerCase(Locale.ROOT),
                actorUserId, actorEmail, needsName, needsName ? salon : null, existingAccount);

        audit.record(bid, actorUserId, "POST", "ASSISTED_SALON", String.valueOf(bid), "/api/admin/assisted-salons", 201,
                trim("Assisted salon created by " + actorEmail + " for " + email + (existingAccount ? " (existing account)" : ""), 250));
        if (existingAccount) {
            // No token and no set-password link: that link would reset the password of an account that already has one.
            // The salon is attached; the owner just signs in to the salon app with their booqi account (the claim
            // happens at that first sign-in). The admin passes this on (item.existingAccount = true).
            log.info("Assisted salon {} attached to existing account {}", bid, ownerId);
            sendReadyExisting(bid);   // "your salon is ready, sign in": no token, no password link
        } else {
            String token = issueToken(bid, ownerId);
            sendInvite(bid, token);   // only queues the mail row; delivery waits for the commit
        }
        return item(bid);
    }

    // ------------------------------------------------------------------ resend / revoke

    @Transactional
    public Map<String, Object> resend(long businessId, String actorEmail, Long actorUserId) {
        Map<String, Object> a = row(businessId);
        if (a.get("claimed_at") != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Sahib artıq şifrə təyin edib");
        int sent = a.get("invite_count") == null ? 0 : ((Number) a.get("invite_count")).intValue();
        if (sent >= MAX_INVITES) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Dəvət limiti dolub (" + MAX_INVITES + ")");
        Object at = a.get("invite_sent_at");
        if (at instanceof Timestamp ts && ts.toLocalDateTime().isAfter(LocalDateTime.now().minusSeconds(RESEND_COOLDOWN_SECONDS))) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Bir dəqiqə gözləyin, sonra yenidən göndərin");
        }
        long ownerId = ((Number) a.get("owner_user_id")).longValue();
        boolean existing = Boolean.TRUE.equals(a.get("existing_account"));
        if (!existing) jdbc.update("UPDATE users SET is_active = TRUE WHERE id = ?", ownerId);   // a revoked invite is brought back by a resend
        unhide(businessId);
        jdbc.update("UPDATE assisted_salons SET revoked_at = NULL, revoked_by_email = NULL, cancel_email_sent_at = NULL WHERE business_id = ?", businessId);
        String token = existing ? null : issueToken(businessId, ownerId);
        if (existing) markInviteSent(businessId);
        audit.record(businessId, actorUserId, "POST", "ASSISTED_SALON", String.valueOf(businessId),
                "/api/admin/assisted-salons/resend", 200, trim("Assisted invite re-sent by " + actorEmail, 250));
        if (existing) sendReadyExisting(businessId);
        else sendInvite(businessId, token);
        return item(businessId);
    }

    @Transactional
    public Map<String, Object> revoke(long businessId, String actorEmail, Long actorUserId) {
        Map<String, Object> a = row(businessId);
        if (a.get("claimed_at") != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Sahib artıq şifrə təyin edib");
        closeInvite(a, businessId, actorEmail, actorUserId);
        return item(businessId);
    }

    /** The revoke itself on an already-locked, unclaimed row: link retired, owner account closed, salon hidden, audited. */
    private void closeInvite(Map<String, Object> a, long businessId, String actorEmail, Long actorUserId) {
        retire((String) a.get("token_hash"));
        jdbc.update("UPDATE assisted_salons SET revoked_at = now(), revoked_by_email = ? WHERE business_id = ?", actorEmail, businessId);
        // The account has no password anyone knows; closing it also shuts the "forgot password" side door.
        // An owner who already had a booqi account keeps it: only the salon is taken away.
        if (!Boolean.TRUE.equals(a.get("existing_account"))) {
            jdbc.update("UPDATE users SET is_active = FALSE WHERE id = ?", ((Number) a.get("owner_user_id")).longValue());
        }
        // A revoked salon is not shown to customers (the admin's own suspension switch, with a marker reason).
        jdbc.update("UPDATE businesses SET suspended_at = now(), suspended_reason = ? WHERE id = ? AND suspended_at IS NULL",
                REVOKED_REASON, businessId);
        audit.record(businessId, actorUserId, "POST", "ASSISTED_SALON", String.valueOf(businessId),
                "/api/admin/assisted-salons/revoke", 200, trim("Assisted invite revoked by " + actorEmail, 250));
    }

    // ------------------------------------------------------------------ cancel (revoke + optional note to the owner)

    static final int CANCEL_MAIL_MAX_CHARS = 1500;
    static final int CANCEL_MAILS_PER_HOUR = 30;
    static final String CANCEL_SUBJECT = "Salon səhifəniz üçün dəvət bağlandı";

    /** The default note: short, plain, no closer. {@code link} is where the owner can join again. */
    static String defaultCancelText(String link) {
        return "Salam, siz üçün booqi-də hazırladığımız salon səhifəsinə dəvət hələ qəbul olunmadığı üçün dəvəti bağlayırıq. "
                + "İstəsəniz, istənilən vaxt yenidən qoşula bilərsiniz: " + link;
    }

    /** What the admin sees before cancelling: the recipient, the exact default text and whether a note already went out. */
    public Map<String, Object> cancelPreview(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT a.owner_email, a.claimed_at, a.revoked_at, a.cancel_email_sent_at, "
                + "a.invite_sent_at FROM assisted_salons a WHERE a.business_id = ?", businessId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Köməkli salon tapılmadı");
        Map<String, Object> a = rows.get(0);
        if (a.get("claimed_at") != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Sahib artıq şifrə təyin edib");
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("email", a.get("owner_email"));
        out.put("subject", CANCEL_SUBJECT);
        out.put("text", defaultCancelText(hubUrl.replaceAll("/+$", "") + "/register"));
        out.put("maxChars", CANCEL_MAIL_MAX_CHARS);
        out.put("alreadyEmailed", a.get("cancel_email_sent_at") != null);
        out.put("revoked", a.get("revoked_at") != null);
        return out;
    }

    /**
     * Close the invite (the existing revoke: link dead, salon archived, reversible by a resend) and, when asked, mail the owner
     * once. 409 when the owner already accepted. Safe to repeat: a second call neither re-revokes nor mails again.
     */
    @Transactional
    public Map<String, Object> cancel(long businessId, boolean sendEmail, String message, String actorEmail, Long actorUserId) {
        Map<String, Object> a = row(businessId);   // locks the row: two admins pressing at once are serialised
        if (a.get("claimed_at") != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Sahib artıq şifrə təyin edib");
        String text = null;
        if (sendEmail) {
            text = message == null || message.isBlank() ? defaultCancelText(hubUrl.replaceAll("/+$", "") + "/register") : cleanMail(message);
            if (text.length() > CANCEL_MAIL_MAX_CHARS) throw bad("Mətn çox uzundur (ən çox " + CANCEL_MAIL_MAX_CHARS + " simvol)");
        }
        if (a.get("revoked_at") == null) closeInvite(a, businessId, actorEmail, actorUserId);
        String to = (String) a.get("owner_email");
        boolean emailed = false;
        boolean alreadyEmailed = a.get("cancel_email_sent_at") != null;
        if (sendEmail && !alreadyEmailed) {
            Integer recent = jdbc.queryForObject("SELECT COUNT(*) FROM assisted_salons WHERE cancel_email_sent_at > now() - interval '1 hour'", Integer.class);
            if (recent != null && recent >= CANCEL_MAILS_PER_HOUR) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Saatlıq e-poçt limiti dolub, bir az sonra yenidən cəhd edin");
            }
            jdbc.update("UPDATE assisted_salons SET cancel_email_sent_at = now() WHERE business_id = ? AND cancel_email_sent_at IS NULL", businessId);
            emailed = messages.sendAssistedSalonInviteCancelled(to, businessId, CANCEL_SUBJECT, text);
            if (!emailed) jdbc.update("UPDATE assisted_salons SET cancel_email_sent_at = NULL WHERE business_id = ?", businessId);
        }
        audit.record(businessId, actorUserId, "POST", "ASSISTED_SALON", String.valueOf(businessId),
                "/api/admin/inbox/assisted/cancel", 200, trim("Assisted invite cancelled by " + actorEmail + "; owner e-mail "
                        + (emailed ? "sent to " + to : sendEmail ? (alreadyEmailed ? "already sent earlier" : "could not be queued") : "not requested"), 250));
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("ok", true);
        out.put("emailSent", emailed);
        out.put("alreadyEmailed", sendEmail && alreadyEmailed);
        out.put("email", to);
        return out;
    }

    /** Plain text only: no control characters, CRLF folded to LF, trimmed. */
    private static String cleanMail(String s) {
        String t = s.replace("\r\n", "\n").replace('\r', '\n').replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").strip();
        if (t.isEmpty()) throw bad("Mətn boş ola bilməz");
        return t;
    }

    // ------------------------------------------------------------------ claim (listener + preview)

    /** The owner set a password (invite link, or the forgot-password flow): the salon is theirs, booking opens. */
    @Override
    @Transactional
    public void onPasswordSet(long userId) {
        List<Long> open = jdbc.queryForList("SELECT business_id FROM assisted_salons WHERE owner_user_id = ? AND claimed_at IS NULL",
                Long.class, userId);
        for (Long bid : open) {
            jdbc.update("UPDATE assisted_salons SET claimed_at = now(), revoked_at = NULL WHERE business_id = ?", bid);
            jdbc.update("UPDATE users SET is_active = TRUE, email_verified = TRUE WHERE id = ?", userId);
            jdbc.update("UPDATE businesses SET online_booking_enabled = TRUE WHERE id = ?", bid);
            unhide(bid);
            audit.record(bid, userId, "POST", "ASSISTED_SALON", String.valueOf(bid), "/api/public/auth/password/reset", 200,
                    "Assisted salon claimed by its owner");
            log.info("Assisted salon {} claimed by owner user {}", bid, userId);
        }
    }

    /** The owner of a salon attached to an account that already existed signed in to the salon panel: it is theirs. */
    @Override
    @Transactional
    public void onHubSignIn(long userId) {
        List<Long> open = jdbc.queryForList("SELECT business_id FROM assisted_salons WHERE owner_user_id = ? "
                + "AND claimed_at IS NULL AND revoked_at IS NULL AND existing_account", Long.class, userId);
        for (Long bid : open) {
            jdbc.update("UPDATE assisted_salons SET claimed_at = now() WHERE business_id = ?", bid);
            jdbc.update("UPDATE businesses SET online_booking_enabled = TRUE WHERE id = ?", bid);
            audit.record(bid, userId, "POST", "ASSISTED_SALON", String.valueOf(bid), "/api/auth/login", 200,
                    "Assisted salon claimed by its owner at first sign-in (existing account)");
            log.info("Assisted salon {} claimed at first sign-in by existing account {}", bid, userId);
        }
    }

    /** What the set-password page shows before asking for a password; 404 for an unknown link, 410 for a dead one. */
    public Map<String, Object> preview(String token) {
        if (token == null || token.isBlank() || token.length() > 200) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Link tapılmadı");
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT b.name AS salon_name, a.owner_name, a.owner_email, "
                + "CASE WHEN a.claimed_at IS NOT NULL THEN 'claimed' WHEN a.revoked_at IS NOT NULL THEN 'revoked' "
                + "WHEN a.token_expires_at IS NULL OR a.token_expires_at < ? THEN 'expired' ELSE 'invited' END AS status "
                + "FROM assisted_salons a JOIN businesses b ON b.id = a.business_id WHERE a.token_hash = ?",
                Timestamp.valueOf(LocalDateTime.now()), sha256(token));
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Link tapılmadı");
        Map<String, Object> r = rows.get(0);
        if (!"invited".equals(r.get("status"))) {
            throw new ResponseStatusException(HttpStatus.GONE, "Bu linkin vaxtı bitib və ya istifadə olunub. Komandamızdan yenisini istəyin.");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("salonName", r.get("salon_name"));
        out.put("ownerName", r.get("owner_name"));
        out.put("email", r.get("owner_email"));
        return out;
    }

    // ------------------------------------------------------------------ read

    public Map<String, Object> list(String status, String q, int page, int size) {
        String st = status == null || status.isBlank() ? null : status.trim().toLowerCase(Locale.ROOT);
        if (st != null && !List.of("invited", "claimed", "expired", "revoked").contains(st)) {
            throw bad("status invited, claimed, expired və ya revoked olmalıdır");
        }
        int sz = Math.max(1, Math.min(size, 100));
        int pg = Math.max(0, page);
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        StringBuilder where = new StringBuilder("WHERE TRUE");
        List<Object> args = new ArrayList<>();
        if (q != null && !q.isBlank()) {
            where.append(" AND (b.name ILIKE ? OR a.owner_email ILIKE ? OR COALESCE(a.owner_name, '') ILIKE ?)");
            String like = "%" + q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        String wrap = "SELECT * FROM (" + LIST_SQL + where + ") x " + (st == null ? "" : "WHERE x.status = ? ");
        List<Object> all = new ArrayList<>();
        all.add(now);
        all.addAll(args);
        if (st != null) all.add(st);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM (" + wrap + ") c", Long.class, all.toArray());
        List<Object> pageArgs = new ArrayList<>(all);
        pageArgs.add(sz);
        pageArgs.add((long) pg * sz);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(wrap + "ORDER BY x.created_at DESC, x.id DESC LIMIT ? OFFSET ?", pageArgs.toArray())) {
            items.add(toItem(r));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", total == null ? 0 : total);
        out.put("page", pg);
        out.put("size", sz);
        out.put("counts", counts());
        return out;
    }

    public Map<String, Long> counts() {
        Map<String, Long> out = new LinkedHashMap<>();
        for (String s : List.of("invited", "claimed", "expired", "revoked")) out.put(s, 0L);
        jdbc.queryForList("SELECT status, COUNT(*) AS n FROM (" + LIST_SQL + ") x GROUP BY status", Timestamp.valueOf(LocalDateTime.now()))
                .forEach(r -> out.put(String.valueOf(r.get("status")), ((Number) r.get("n")).longValue()));
        return out;
    }

    public Map<String, Object> item(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(LIST_SQL + "WHERE a.business_id = ?", Timestamp.valueOf(LocalDateTime.now()), businessId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Köməkli salon tapılmadı");
        return toItem(rows.get(0));
    }

    public List<Map<String, Object>> packs() {
        List<Map<String, Object>> out = new ArrayList<>();
        ServicePacks.ALL.values().forEach(p -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", p.key());
            m.put("label", p.label());
            List<Map<String, Object>> items = new ArrayList<>();
            p.items().forEach(i -> {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("category", i.category());
                s.put("name", i.name());
                s.put("durationMin", i.durationMin());
                s.put("price", i.priceValue());
                s.put("priceType", i.priceType());
                items.add(s);
            });
            m.put("services", items);
            out.add(m);
        });
        return out;
    }

    // ------------------------------------------------------------------ internals

    private Map<String, Object> toItem(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("salonName", r.get("salon_name"));
        m.put("ownerName", r.get("owner_name"));
        m.put("ownerEmail", r.get("owner_email"));
        m.put("phone", r.get("phone"));
        m.put("district", r.get("district"));
        m.put("latitude", r.get("latitude"));
        m.put("longitude", r.get("longitude"));
        m.put("serviceTemplate", r.get("service_template"));
        m.put("needsName", Boolean.TRUE.equals(r.get("needs_name_now")));
        m.put("serviceCount", r.get("service_count"));
        m.put("status", r.get("status"));
        m.put("createdBy", r.get("created_by_email"));
        m.put("createdAt", r.get("created_at"));
        m.put("inviteSentAt", r.get("invite_sent_at"));
        m.put("inviteCount", r.get("invite_count"));
        m.put("inviteQueued", Boolean.TRUE.equals(r.get("invite_queued")));
        m.put("expiresAt", r.get("token_expires_at"));
        m.put("existingAccount", Boolean.TRUE.equals(r.get("existing_account")));
        m.put("claimedAt", r.get("claimed_at"));
        m.put("revokedAt", r.get("revoked_at"));
        Object code = r.get("public_code");
        m.put("publicPath", code == null ? null : "/salon/" + SalonSlugs.slug(String.valueOf(r.get("salon_name")), String.valueOf(code)));
        return m;
    }

    /** Undo the revoke's hiding, and only that: a suspension an admin set for another reason stays. */
    private void unhide(long businessId) {
        jdbc.update("UPDATE businesses SET suspended_at = NULL, suspended_reason = NULL WHERE id = ? AND suspended_reason = ?",
                businessId, REVOKED_REASON);
    }

    private Map<String, Object> row(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM assisted_salons WHERE business_id = ? FOR UPDATE", businessId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Köməkli salon tapılmadı");
        return rows.get(0);
    }

    /** A fresh single-use token; any earlier one stops working. Returns the raw token (never stored). */
    private String issueToken(long businessId, long ownerId) {
        String old = jdbc.query("SELECT token_hash FROM assisted_salons WHERE business_id = ?",
                rs -> rs.next() ? rs.getString(1) : null, businessId);
        retire(old);
        String token = randomToken();
        LocalDateTime expires = LocalDateTime.now().plusDays(ttlDays);
        jdbc.update("INSERT INTO password_reset_tokens (user_id, token_hash, expires_at) VALUES (?, ?, ?)",
                ownerId, sha256(token), Timestamp.valueOf(expires));
        jdbc.update("UPDATE assisted_salons SET token_hash = ?, token_expires_at = ?, invite_sent_at = ?, "
                + "invite_count = invite_count + 1, invite_queued = FALSE WHERE business_id = ?", sha256(token),
                Timestamp.valueOf(expires), Timestamp.valueOf(LocalDateTime.now()), businessId);
        return token;
    }

    private void retire(String tokenHash) {
        if (tokenHash != null) jdbc.update("UPDATE password_reset_tokens SET used_at = NOW() WHERE token_hash = ? AND used_at IS NULL", tokenHash);
    }

    /** Existing-account counterpart of issueToken: the same counters, but no token row. */
    private void markInviteSent(long businessId) {
        jdbc.update("UPDATE assisted_salons SET invite_sent_at = ?, invite_count = invite_count + 1, invite_queued = FALSE "
                + "WHERE business_id = ?", Timestamp.valueOf(LocalDateTime.now()), businessId);
    }

    /** "Your salon is ready, sign in" for an owner who already has an account; same android-queue behaviour as sendInvite. */
    private void sendReadyExisting(long businessId) {
        try {
            Map<String, Object> r = jdbc.queryForMap("SELECT a.owner_email, a.owner_name, b.name FROM assisted_salons a "
                    + "JOIN businesses b ON b.id = a.business_id WHERE a.business_id = ?", businessId);
            try {
                if (androidTesters != null) {
                    androidTesters.queueQuietly((String) r.get("owner_email"), (String) r.get("owner_name"), "BUSINESS", "OWNER");
                }
            } catch (RuntimeException e) {
                log.warn("Android tester auto-queue failed for salon {}: {}", businessId, e.toString());
            }
            boolean queued = messages.sendAssistedSalonReadyExisting((String) r.get("owner_email"), (String) r.get("owner_name"),
                    businessId, (String) r.get("name"), hubUrl.replaceAll("/+$", "") + "/login");
            jdbc.update("UPDATE assisted_salons SET invite_queued = ? WHERE business_id = ?", queued, businessId);
            if (!queued) log.warn("Ready-to-sign-in mail for salon {} could not be queued; resend from the admin", businessId);
        } catch (Exception e) {
            log.warn("Ready-to-sign-in mail for salon {} failed: {}; resend from the admin", businessId, e.toString());
        }
    }

    private void sendInvite(long businessId, String token) {
        try {
            Map<String, Object> r = jdbc.queryForMap("SELECT a.owner_email, a.owner_name, b.name, "
                    + "(a.needs_name AND b.name = a.placeholder_name) AS needs_name FROM assisted_salons a "
                    + "JOIN businesses b ON b.id = a.business_id WHERE a.business_id = ?", businessId);
            String link = hubUrl.replaceAll("/+$", "") + "/claim?token=" + token;
            try {
                if (androidTesters != null) {
                    androidTesters.queueQuietly((String) r.get("owner_email"), (String) r.get("owner_name"), "BUSINESS", "OWNER");
                }
            } catch (RuntimeException e) {
                log.warn("Android tester auto-queue failed for salon {}: {}", businessId, e.toString());
            }
            boolean queued = messages.sendAssistedSalonInvite((String) r.get("owner_email"), (String) r.get("owner_name"), businessId,
                    (String) r.get("name"), link, ttlDays, Boolean.TRUE.equals(r.get("needs_name")));
            jdbc.update("UPDATE assisted_salons SET invite_queued = ? WHERE business_id = ?", queued, businessId);
            if (!queued) log.warn("Assisted invite for salon {} could not be queued; resend from the admin", businessId);
        } catch (Exception e) {
            log.warn("Assisted invite for salon {} failed: {}; resend from the admin", businessId, e.toString());
        }
    }

    private record ServicesRow(String category, String name, int durationMin, BigDecimal price, BigDecimal priceMax, String priceType) {}

    private List<ServicesRow> resolveServices(CreateRequest req) {
        List<ServicesRow> out = new ArrayList<>();
        boolean hasCustom = req.services() != null && !req.services().isEmpty();
        String tpl = req.serviceTemplate() == null ? "" : req.serviceTemplate().trim().toLowerCase(Locale.ROOT);
        if (hasCustom) {
            if (req.services().size() > MAX_SERVICES) throw bad("Ən çox " + MAX_SERVICES + " xidmət əlavə etmək olar");
            for (ServiceInput s : req.services()) {
                String name = s == null ? null : clean(s.name(), 255);
                if (name == null) throw bad("Hər xidmətin adı olmalıdır");
                int dur = s.durationMin() == null ? 0 : s.durationMin();
                if (dur < 5 || dur > 720) throw bad("Xidmətin müddəti 5 ilə 720 dəqiqə arasında olmalıdır: " + name);
                BigDecimal price = s.price();
                if (price == null || price.signum() < 0 || price.compareTo(new BigDecimal("100000")) > 0) throw bad("Xidmətin qiyməti düzgün deyil: " + name);
                String type = s.priceType() == null || s.priceType().isBlank() ? "FIXED" : s.priceType().trim().toUpperCase(Locale.ROOT);
                if (!PRICE_TYPES.contains(type)) throw bad("Qiymət növü FIXED, FROM və ya RANGE olmalıdır");
                BigDecimal max = null;
                if ("RANGE".equals(type)) {
                    max = s.priceMax();
                    if (max == null || max.compareTo(price) < 0) throw bad("Qiymət aralığının yuxarı həddi düzgün deyil: " + name);
                }
                String cat = clean(s.category(), 255);
                out.add(new ServicesRow(cat == null ? "Xidmətlər" : cat, name, dur, price, max, type));
            }
            return out;
        }
        // No pack and no custom list: the salon starts without services and the owner adds their own.
        if (tpl.isEmpty()) return out;
        ServicePacks.Pack pack = ServicePacks.ALL.get(tpl);
        if (pack == null) throw bad("Xidmət paketi tanınmadı");
        pack.items().forEach(i -> out.add(new ServicesRow(i.category(), i.name(), i.durationMin(), i.priceValue(), null, i.priceType())));
        return out;
    }

    private static String categoryOf(String template) {
        ServicePacks.Pack p = template == null ? null : ServicePacks.ALL.get(template.trim().toLowerCase(Locale.ROOT));
        return p == null ? "Other" : p.businessCategory();
    }

    private record HourRow(String day, boolean open, LocalTime start, LocalTime end) {}

    private List<HourRow> resolveHours(List<HourInput> in) {
        Map<String, HourRow> byDay = new LinkedHashMap<>();
        for (String d : DAYS) {
            boolean weekend = d.equals("SUNDAY");
            byDay.put(d, new HourRow(d, !weekend, LocalTime.of(10, 0), LocalTime.of(19, 0)));
        }
        if (in != null) {
            for (HourInput h : in) {
                if (h == null || h.day() == null || !DAYS.contains(h.day().trim().toUpperCase(Locale.ROOT))) throw bad("Həftənin günü düzgün deyil");
                String d = h.day().trim().toUpperCase(Locale.ROOT);
                boolean open = !Boolean.FALSE.equals(h.open());
                try {
                    LocalTime s = h.start() == null ? LocalTime.of(10, 0) : LocalTime.parse(h.start().trim());
                    LocalTime e = h.end() == null ? LocalTime.of(19, 0) : LocalTime.parse(h.end().trim());
                    if (open && !s.isBefore(e)) throw bad("İş saatlarında başlama vaxtı bitmədən əvvəl olmalıdır: " + d);
                    byDay.put(d, new HourRow(d, open, s, e));
                } catch (java.time.format.DateTimeParseException ex) {
                    throw bad("İş saatı HH:mm formatında olmalıdır");
                }
            }
        }
        return new ArrayList<>(byDay.values());
    }

    /** "leyla.mammadova+x@mail.az" → "Leyla Mammadova": up to three capitalised words of the local part. */
    static String nameFromEmail(String email) {
        String local = email.substring(0, Math.max(0, email.indexOf('@')));
        StringBuilder out = new StringBuilder();
        int n = 0;
        for (String w : local.split("[^\\p{L}]+")) {
            if (w.isEmpty() || n == 3) continue;
            if (out.length() > 0) out.append(' ');
            out.append(w.substring(0, 1).toUpperCase(Locale.ROOT)).append(w.substring(1).toLowerCase(Locale.ROOT));
            n++;
        }
        return out.length() == 0 ? "Sahib" : out.toString();
    }

    /** One row of a bulk create. status: created, exists, invalid, limit, error. */
    public Map<String, Object> bulkRow(String email, CreateRequest base, String actorEmail, Long actorUserId, java.util.Set<String> seen) {
        Map<String, Object> out = new LinkedHashMap<>();
        String e = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        out.put("email", e);
        if (!EMAIL.matcher(e).matches() || e.length() > 255) {
            out.put("status", "invalid");
            out.put("message", "E-poçt düzgün deyil");
            return out;
        }
        if (!seen.add(e)) {
            out.put("status", "exists");
            out.put("message", "Siyahıda təkrarlanır");
            return out;
        }
        try {
            CreateRequest r = new CreateRequest(null, null, e, base == null ? null : base.phone(), base == null ? null : base.district(),
                    base == null ? null : base.address(), base == null ? null : base.serviceTemplate(),
                    base == null ? null : base.services(), base == null ? null : base.hours(),
                    null, null);   // a shared default pin would stack every salon on one point
            Map<String, Object> item = createAndReturn(r, actorEmail, actorUserId);
            out.put("status", "created");
            out.put("id", item.get("id"));
        } catch (ResponseStatusException ex) {
            int code = ex.getStatusCode().value();
            out.put("status", code == 409 ? "exists" : code == 429 ? "limit" : code == 400 ? "invalid" : "error");
            out.put("message", ex.getReason());
        } catch (RuntimeException ex) {
            log.warn("Bulk assisted create for one row failed: {}", ex.toString());
            out.put("status", "error");
            out.put("message", "Gözlənilməz xəta");
        }
        return out;
    }

    private Map<String, Object> createAndReturn(CreateRequest r, String actorEmail, Long actorUserId) {
        return self == null ? create(r, actorEmail, actorUserId) : self.create(r, actorEmail, actorUserId);
    }

    private static ResponseStatusException exists(String email) {
        return new com.booksy.platform.web.CodedStatusException(HttpStatus.CONFLICT,
                "Bu e-poçt artıq qeydiyyatdadır: bu e-poçtla (" + email + ") artıq booqi hesabı var. Köməkli qeydiyyat yalnız yeni e-poçt üçündür.",
                com.booksy.platform.identity.IdentityNormalizer.EMAIL_TAKEN);
    }

    private static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }

    private static String clean(String s, int max) {
        if (s == null || s.isBlank()) return null;
        String t = s.trim();
        if (t.length() > max) throw bad("Mətn çox uzundur (ən çox " + max + " simvol)");
        return t;
    }

    private static String trim(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static String randomToken() {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 is required by the platform", impossible);
        }
    }

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }
}
