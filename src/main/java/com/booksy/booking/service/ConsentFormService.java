package com.booksy.booking.service;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.IdRefs;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * FG-W4-02: digital forms and consent.
 *
 * <p>A salon builds a form and attaches it to services. When a visit for such a service is booked,
 * a submission is opened with an unguessable token and an expiry at the end of the visit. The
 * client fills it through that link (no login) and signs with a typed full name plus a consent
 * tick. The answers are kept with the signed name and time. Answers to sensitive fields are shown
 * to the owner, managers and the staff member who did the visit; everyone else on the team sees
 * the rest of the form.
 */
@Service
public class ConsentFormService {

    static final Set<String> TYPES = Set.of("TEXT", "LONG_TEXT", "YES_NO", "CHOICE", "DATE", "CONSENT", "SIGNATURE");
    static final ZoneId SALON_ZONE = ZoneId.of("Asia/Baku");
    private static final int MAX_FIELDS = 40;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final PublicIds publicIds;

    public ConsentFormService(JdbcTemplate jdbc, PublicIds publicIds) {
        this.jdbc = jdbc;
        this.publicIds = publicIds;
    }

    // ---------------------------------------------------------------- builder (salon staff)

    public List<Map<String, Object>> list(long businessId) {
        List<Map<String, Object>> forms = jdbc.queryForList(
                "SELECT id, public_id, name FROM consent_forms WHERE business_id = ? ORDER BY name, id", businessId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> f : forms) {
            out.add(view(((Number) f.get("id")).longValue(), f));
        }
        return out;
    }

    @Transactional
    public Map<String, Object> create(long businessId, FormRequest req) {
        if (req == null) throw bad("Request body is required");
        Long formId = jdbc.queryForObject(
                "INSERT INTO consent_forms (business_id, name) VALUES (?, ?) RETURNING id",
                Long.class, businessId, cleanName(req.name()));
        saveFields(formId, req.fields());
        if (req.serviceIds() != null) attachServices(businessId, formId, req.serviceIds());
        return view(formId, formRow(formId));
    }

    @Transactional
    public Map<String, Object> update(long formId, FormRequest req) {
        if (req == null) throw bad("Request body is required");
        Map<String, Object> cur = formRow(formId);
        long businessId = ((Number) cur.get("business_id")).longValue();
        jdbc.update("UPDATE consent_forms SET name = ?, updated_at = NOW() WHERE id = ?", cleanName(req.name()), formId);
        saveFields(formId, req.fields());
        if (req.serviceIds() != null) attachServices(businessId, formId, req.serviceIds());
        return view(formId, formRow(formId));
    }

    private Map<String, Object> formRow(long formId) {
        try {
            return jdbc.queryForMap("SELECT id, business_id, public_id, name FROM consent_forms WHERE id = ?", formId);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Form not found");
        }
    }

    private Map<String, Object> view(long formId, Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(row.get("public_id")));
        out.put("name", row.get("name"));
        out.put("fields", jdbc.queryForList(
                "SELECT field_key, field_type, label_az, label_en, label_ru, options, required, sensitive "
                + "FROM consent_form_fields WHERE form_id = ? ORDER BY position", formId)
                .stream().map(ConsentFormService::fieldView).toList());
        out.put("serviceIds", jdbc.queryForList(
                "SELECT CAST(s.public_id AS VARCHAR) FROM consent_form_services cfs "
                + "JOIN services s ON s.id = cfs.service_id WHERE cfs.form_id = ? ORDER BY s.id", String.class, formId));
        return out;
    }

    private static Map<String, Object> fieldView(Map<String, Object> r) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("key", r.get("field_key"));
        f.put("type", r.get("field_type"));
        f.put("labelAz", r.get("label_az"));
        f.put("labelEn", r.get("label_en"));
        f.put("labelRu", r.get("label_ru"));
        f.put("options", parseOptions(r.get("options")));
        f.put("required", Boolean.TRUE.equals(r.get("required")));
        f.put("sensitive", Boolean.TRUE.equals(r.get("sensitive")));
        return f;
    }

    private void saveFields(long formId, List<FieldRequest> fields) {
        if (fields == null) return;
        if (fields.size() > MAX_FIELDS) throw bad("A form can have at most " + MAX_FIELDS + " fields");
        jdbc.update("DELETE FROM consent_form_fields WHERE form_id = ?", formId);
        Set<String> keys = new HashSet<>();
        int pos = 0;
        for (FieldRequest f : fields) {
            if (f == null) throw bad("A field is missing");
            String type = f.type() == null ? "" : f.type().trim().toUpperCase(Locale.ROOT);
            if (!TYPES.contains(type)) throw bad("Unknown field type");
            String labelAz = clean(f.labelAz(), 500);
            String labelEn = clean(f.labelEn(), 500);
            String labelRu = clean(f.labelRu(), 500);
            if (labelAz == null && labelEn == null && labelRu == null) throw bad("Every field needs a label");
            List<String> options = cleanOptions(f.options());
            if ("CHOICE".equals(type) && options.size() < 2) throw bad("A choice field needs at least two options");
            String key = f.key() != null && f.key().matches("[A-Za-z0-9_-]{1,64}") ? f.key() : randomKey();
            while (!keys.add(key)) key = randomKey();
            jdbc.update(
                    "INSERT INTO consent_form_fields (form_id, field_key, position, field_type, label_az, label_en, "
                    + "label_ru, options, required, sensitive) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    formId, key, pos++, type, nz(labelAz), nz(labelEn), nz(labelRu),
                    options.isEmpty() ? null : String.join("\n", options),
                    Boolean.TRUE.equals(f.required()), Boolean.TRUE.equals(f.sensitive()));
        }
    }

    private void attachServices(long businessId, long formId, List<Object> serviceIds) {
        jdbc.update("DELETE FROM consent_form_services WHERE form_id = ?", formId);
        for (Object raw : serviceIds) {
            long serviceId = serviceId(raw);
            Integer own = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM services WHERE id = ? AND business_id = ?", Integer.class, serviceId, businessId);
            if (own == null || own == 0) throw bad("Service not found in this salon");
            // A service has one form: attaching it here takes it off any other form.
            jdbc.update("DELETE FROM consent_form_services WHERE service_id = ?", serviceId);
            jdbc.update("INSERT INTO consent_form_services (service_id, form_id) VALUES (?, ?)", serviceId, formId);
        }
    }

    private long serviceId(Object raw) {
        try {
            Long id = IdRefs.toId(publicIds, PublicIdKind.SERVICE, raw);
            if (id == null) throw bad("Service not found in this salon");
            return id;
        } catch (RuntimeException e) {
            throw bad("Service not found in this salon");
        }
    }

    // ---------------------------------------------------------------- booking hook

    /**
     * Called when a visit is booked: if its service has a form, open a submission for the visit,
     * valid until the visit ends. Runs inside the booking's transaction.
     */
    public void openForAppointment(long appointmentId) {
        List<Long> forms = jdbc.queryForList(
                "SELECT cfs.form_id FROM consent_form_services cfs JOIN appointments a ON a.service_id = cfs.service_id "
                + "WHERE a.id = ?", Long.class, appointmentId);
        for (Long formId : forms) {
            jdbc.update(
                    "INSERT INTO consent_submissions (business_id, form_id, appointment_id, client_id, staff_id, token, expires_at) "
                    + "SELECT a.business_id, ?, a.id, a.client_id, a.staff_id, ?, a.appointment_date + a.end_time "
                    + "FROM appointments a WHERE a.id = ? ON CONFLICT (appointment_id, form_id) DO NOTHING",
                    formId, newToken(), appointmentId);
        }
    }

    /** Base of the customer site, where the form page lives (app.customer-web-url). */
    @org.springframework.beans.factory.annotation.Value("${app.customer-web-url:https://getbooqi.tech}")
    private String customerWebUrl = "https://getbooqi.tech";

    /**
     * The client's form link for a visit, for the confirmation email: the first form of the
     * visit that is still open (not signed, not expired). Null when the visit has no open form.
     */
    public String fillLinkForAppointment(long appointmentId) {
        List<String> tokens = jdbc.queryForList(
                "SELECT cs.token FROM consent_submissions cs JOIN appointments a ON a.id = cs.appointment_id "
                + "WHERE cs.status = 'OPEN' AND cs.expires_at > NOW() "
                + "AND (a.id = ? OR (a.visit_id IS NOT NULL AND a.visit_id = "
                + "(SELECT x.visit_id FROM appointments x WHERE x.id = ?))) "
                + "ORDER BY (a.id = ?) DESC, cs.id LIMIT 1",
                String.class, appointmentId, appointmentId, appointmentId);
        return tokens.isEmpty() ? null : linkFor(tokens.get(0));
    }

    /**
     * The open form links of each visit in a customer's own list (appointment id to links). Only
     * submissions still open and not expired; signed or expired forms are left out.
     */
    public Map<Long, List<String>> openFormLinks(java.util.Collection<Long> appointmentIds) {
        Map<Long, List<String>> out = new HashMap<>();
        if (appointmentIds == null || appointmentIds.isEmpty()) return out;
        String in = String.join(",", java.util.Collections.nCopies(appointmentIds.size(), "?"));
        jdbc.query("SELECT appointment_id, token FROM consent_submissions WHERE status = 'OPEN' "
                + "AND expires_at > NOW() AND appointment_id IN (" + in + ") ORDER BY appointment_id, id",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> out
                        .computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(linkFor(rs.getString(2))),
                appointmentIds.toArray());
        return out;
    }

    /** The link a client opens: {customer-web-url}/forms?t=TOKEN. */
    String linkFor(String token) {
        String base = customerWebUrl == null ? "https://getbooqi.tech" : customerWebUrl.replaceAll("/+$", "");
        return base + "/forms?t=" + token;
    }

    // ---------------------------------------------------------------- the client's link (no login)

    /** What the client sees behind the link: the form, or that it is signed or expired. */
    public Map<String, Object> publicForm(String token) {
        Map<String, Object> s = submission(token);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("formName", s.get("form_name"));
        out.put("expiresAt", String.valueOf(s.get("expires_at")));
        String status = status(s);
        out.put("status", status);
        if ("SIGNED".equals(status)) {
            out.put("signedName", s.get("signed_name"));
            out.put("signedAt", String.valueOf(s.get("signed_at")));
        }
        if ("OPEN".equals(status)) {
            out.put("fields", jdbc.queryForList(
                    "SELECT field_key, field_type, label_az, label_en, label_ru, options, required, sensitive "
                    + "FROM consent_form_fields WHERE form_id = ? ORDER BY position", s.get("form_id"))
                    .stream().map(ConsentFormService::fieldView).toList());
        }
        return out;
    }

    /** The client signs: answers, a typed full name and the consent tick. Single use. */
    @Transactional
    public Map<String, Object> sign(String token, SignRequest body) {
        Map<String, Object> s = submissionForUpdate(token);
        String status = status(s);
        if ("SIGNED".equals(status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "This form is already signed");
        if ("EXPIRED".equals(status)) throw new ResponseStatusException(HttpStatus.GONE, "This form link has expired");
        if (body == null || !Boolean.TRUE.equals(body.consent())) {
            throw bad("Tick the consent to sign");
        }
        long submissionId = ((Number) s.get("id")).longValue();
        List<Map<String, Object>> fields = jdbc.queryForList(
                "SELECT field_key, field_type, label_az, label_en, label_ru, options, required, sensitive "
                + "FROM consent_form_fields WHERE form_id = ? ORDER BY position", s.get("form_id"));
        List<Stored> answers = validate(fields, body.answers() == null ? Map.of() : body.answers(), body.locale());

        String signedName = null;
        for (Map<String, Object> f : fields) {
            if ("SIGNATURE".equals(f.get("field_type"))) {
                signedName = answers.stream().filter(a -> a.key().equals(f.get("field_key")))
                        .map(Stored::value).findFirst().orElse(null);
            }
        }
        if (signedName == null) signedName = nameOf(body.signedName());
        if (signedName == null) throw bad("Type your full name to sign");

        LocalDateTime now = LocalDateTime.now(SALON_ZONE);
        for (Stored a : answers) {
            jdbc.update("INSERT INTO consent_answers (submission_id, field_key, field_type, label, sensitive, value, position) "
                    + "VALUES (?,?,?,?,?,?,?)", submissionId, a.key(), a.type(), a.label(), a.sensitive(), a.value(), a.position());
        }
        jdbc.update("UPDATE consent_submissions SET status = 'SIGNED', signed_name = ?, signed_at = ? WHERE id = ?",
                signedName, Timestamp.valueOf(now), submissionId);
        return Map.of("status", "SIGNED", "signedName", signedName);
    }

    // ---------------------------------------------------------------- the client card (salon staff)

    /**
     * The signed forms of one client. Sensitive answers are included only for the owner, a manager,
     * or the staff member who did that visit; for everyone else they are marked hidden.
     */
    public List<Map<String, Object>> clientSubmissions(long clientId, Long callerUserId) {
        Long businessId = jdbc.query("SELECT business_id FROM clients WHERE id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, clientId);
        if (businessId == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");
        Viewer viewer = viewer(businessId, callerUserId);
        List<Map<String, Object>> subs = jdbc.queryForList(
                "SELECT cs.id, CAST(cs.public_id AS VARCHAR) AS public_id, cs.staff_id, cs.signed_name, cs.signed_at, "
                + "cf.name AS form_name FROM consent_submissions cs JOIN consent_forms cf ON cf.id = cs.form_id "
                + "WHERE cs.client_id = ? AND cs.status = 'SIGNED' ORDER BY cs.signed_at DESC, cs.id DESC", clientId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> s : subs) {
            boolean canSeeSensitive = viewer.privileged()
                    || (viewer.staffId() != null && s.get("staff_id") != null
                        && ((Number) s.get("staff_id")).longValue() == viewer.staffId());
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", s.get("public_id"));
            view.put("formName", s.get("form_name"));
            view.put("signedName", s.get("signed_name"));
            view.put("signedAt", String.valueOf(s.get("signed_at")));
            List<Map<String, Object>> answers = new ArrayList<>();
            for (Map<String, Object> a : jdbc.queryForList(
                    "SELECT field_key, field_type, label, sensitive, value FROM consent_answers "
                    + "WHERE submission_id = ? ORDER BY position", s.get("id"))) {
                boolean hidden = Boolean.TRUE.equals(a.get("sensitive")) && !canSeeSensitive;
                Map<String, Object> ans = new LinkedHashMap<>();
                ans.put("key", a.get("field_key"));
                ans.put("type", a.get("field_type"));
                ans.put("label", a.get("label"));
                ans.put("sensitive", Boolean.TRUE.equals(a.get("sensitive")));
                ans.put("hidden", hidden);
                ans.put("value", hidden ? null : a.get("value"));
                answers.add(ans);
            }
            view.put("answers", answers);
            out.add(view);
        }
        return out;
    }

    private record Viewer(boolean privileged, Long staffId) {}

    /** Owner or manager sees everything; a team member sees sensitive answers only for their own visits. */
    private Viewer viewer(long businessId, Long userId) {
        if (userId == null) return new Viewer(false, null);
        Long owner = jdbc.query("SELECT owner_id FROM businesses WHERE id = ?",
                rs -> rs.next() ? (Long) rs.getObject(1) : null, businessId);
        boolean ownerAccount = owner != null && owner.longValue() == userId;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT s.id, s.role, r.is_owner, r.name FROM staff s LEFT JOIN business_roles r ON r.id = s.role_id "
                + "WHERE s.business_id = ? AND s.user_id = ? AND s.is_active = TRUE", businessId, userId);
        if (rows.isEmpty()) return new Viewer(ownerAccount, null);
        Map<String, Object> r = rows.get(0);
        boolean owns = "OWNER".equalsIgnoreCase(String.valueOf(r.get("role"))) || Boolean.TRUE.equals(r.get("is_owner"));
        boolean manager = "MANAGER".equalsIgnoreCase(String.valueOf(r.get("role")))
                || "manager".equalsIgnoreCase(String.valueOf(r.get("name")));
        return new Viewer(ownerAccount || owns || manager, ((Number) r.get("id")).longValue());
    }

    // ---------------------------------------------------------------- answers

    /** One stored answer, as it is written at signing. */
    record Stored(String key, String type, String label, boolean sensitive, String value, int position) {}

    /**
     * Checks every answer against its field and returns what to store, in form order. A required
     * field must be answered; a consent or signature field must carry its value.
     */
    static List<Stored> validate(List<Map<String, Object>> fields, Map<String, Object> answers, String locale) {
        Set<String> known = new HashSet<>();
        for (Map<String, Object> f : fields) known.add(String.valueOf(f.get("field_key")));
        for (String key : answers.keySet()) {
            if (!known.contains(key)) throw bad("This form has no question " + key);
        }
        List<Stored> out = new ArrayList<>();
        int pos = 0;
        for (Map<String, Object> f : fields) {
            String key = String.valueOf(f.get("field_key"));
            String type = String.valueOf(f.get("field_type"));
            boolean required = Boolean.TRUE.equals(f.get("required"));
            String label = labelFor(f, locale);
            String value = normalise(type, answers.get(key), parseOptions(f.get("options")), label);
            if (value == null && required) throw bad(label + " is required");
            if ("CONSENT".equals(type) && required && !"yes".equals(value)) throw bad(label + " must be ticked");
            out.add(new Stored(key, type, label, Boolean.TRUE.equals(f.get("sensitive")), value, pos++));
        }
        return out;
    }

    static String normalise(String type, Object raw, List<String> options, String label) {
        String s = raw == null ? "" : String.valueOf(raw).trim();
        switch (type) {
            case "YES_NO" -> {
                if (raw instanceof Boolean b) return b ? "yes" : "no";
                if (s.isEmpty()) return null;
                if (s.equalsIgnoreCase("yes") || s.equalsIgnoreCase("true")) return "yes";
                if (s.equalsIgnoreCase("no") || s.equalsIgnoreCase("false")) return "no";
                throw bad(label + ": answer yes or no");
            }
            case "CONSENT" -> {
                if (Boolean.TRUE.equals(raw) || s.equalsIgnoreCase("true")) return "yes";
                if (s.isEmpty() || Boolean.FALSE.equals(raw) || s.equalsIgnoreCase("false")) return null;
                throw bad(label + ": tick to agree");
            }
            case "CHOICE" -> {
                if (s.isEmpty()) return null;
                if (!options.contains(s)) throw bad(label + ": pick one of the options");
                return s;
            }
            case "DATE" -> {
                if (s.isEmpty()) return null;
                try {
                    return LocalDate.parse(s).toString();
                } catch (RuntimeException e) {
                    throw bad(label + ": use a date");
                }
            }
            case "TEXT" -> {
                if (s.isEmpty()) return null;
                if (s.length() > 255) throw bad(label + ": at most 255 characters");
                return s;
            }
            case "LONG_TEXT" -> {
                if (s.isEmpty()) return null;
                if (s.length() > 2000) throw bad(label + ": at most 2000 characters");
                return s;
            }
            case "SIGNATURE" -> {
                if (s.isEmpty()) return null;
                if (s.length() < 3 || s.length() > 120) throw bad(label + ": type your full name");
                return s;
            }
            default -> throw bad("Unknown field type");
        }
    }

    static String labelFor(Map<String, Object> f, String locale) {
        String loc = locale == null ? "" : locale.trim().toLowerCase(Locale.ROOT);
        String az = str(f.get("label_az")), en = str(f.get("label_en")), ru = str(f.get("label_ru"));
        String preferred = switch (loc) {
            case "az" -> az;
            case "ru" -> ru;
            default -> en;
        };
        for (String candidate : new String[]{preferred, en, az, ru}) {
            if (candidate != null && !candidate.isBlank()) return candidate;
        }
        return String.valueOf(f.get("field_key"));
    }

    // ---------------------------------------------------------------- helpers

    private Map<String, Object> submission(String token) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT cs.id, cs.form_id, cs.status, cs.expires_at, cs.signed_name, cs.signed_at, cf.name AS form_name "
                + "FROM consent_submissions cs JOIN consent_forms cf ON cf.id = cs.form_id WHERE cs.token = ?", tokenArg(token));
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "This link is not valid");
        return rows.get(0);
    }

    private Map<String, Object> submissionForUpdate(String token) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT cs.id, cs.form_id, cs.status, cs.expires_at, cs.signed_name, cs.signed_at, cf.name AS form_name "
                + "FROM consent_submissions cs JOIN consent_forms cf ON cf.id = cs.form_id WHERE cs.token = ? FOR UPDATE",
                tokenArg(token));
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "This link is not valid");
        return rows.get(0);
    }

    private static String tokenArg(String token) {
        return token == null || token.length() > 64 ? "" : token;
    }

    private static String status(Map<String, Object> s) {
        if ("SIGNED".equals(String.valueOf(s.get("status")))) return "SIGNED";
        Object exp = s.get("expires_at");
        if (exp instanceof Timestamp ts && LocalDateTime.now(SALON_ZONE).isAfter(ts.toLocalDateTime())) return "EXPIRED";
        return "OPEN";
    }

    private static String cleanName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) throw bad("A form needs a name");
        if (n.length() > 200) throw bad("The form name is too long");
        return n;
    }

    private static String nameOf(String typed) {
        String n = typed == null ? "" : typed.trim();
        if (n.length() < 3 || n.length() > 120) return null;
        return n;
    }

    private static String clean(String v, int max) {
        if (v == null) return null;
        String t = v.trim();
        if (t.isEmpty()) return null;
        if (t.length() > max) throw bad("A label is at most " + max + " characters");
        return t;
    }

    private static List<String> cleanOptions(List<String> options) {
        List<String> out = new ArrayList<>();
        if (options == null) return out;
        for (String o : options) {
            String t = o == null ? "" : o.trim();
            if (!t.isEmpty() && !out.contains(t)) {
                if (t.length() > 120) throw bad("An option is at most 120 characters");
                out.add(t);
            }
        }
        if (out.size() > 30) throw bad("A choice has at most 30 options");
        return out;
    }

    private static List<String> parseOptions(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String o : String.valueOf(raw).split("\n")) {
            if (!o.isBlank()) out.add(o.trim());
        }
        return out;
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static String nz(String v) {
        return v == null ? "" : v;
    }

    private static String randomKey() {
        byte[] b = new byte[6];
        RANDOM.nextBytes(b);
        return "f" + Base64.getUrlEncoder().withoutPadding().encodeToString(b).replace('-', 'x').replace('_', 'y');
    }

    static String newToken() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }

    /** Create or update body. {@code serviceIds} null leaves the attached services as they are. */
    public record FormRequest(String name, List<FieldRequest> fields, List<Object> serviceIds) {}

    public record FieldRequest(String key, String type, String labelAz, String labelEn, String labelRu,
                               List<String> options, Boolean required, Boolean sensitive) {}

    /** The client's signature: answers keyed by field, a typed full name and the consent tick. */
    public record SignRequest(String locale, String signedName, Boolean consent, Map<String, Object> answers) {}
}
