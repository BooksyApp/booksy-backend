package com.booksy.booking.service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * FG-W1-02: a migrating salon imports its client list (CSV/XLSX parsed in the hub, mapped to
 * these fields). {@link #plan} classifies every row — new, duplicate of an existing client,
 * duplicate of an earlier row, or an error with its reason — and {@link #run} applies it in one
 * transaction: new clients in one batch, duplicates merged into the existing record (only empty
 * fields are filled, notes appended). Phones are stored as E.164 (the salon's country is the
 * default), duplicates are matched on e-mail or phone, and an imported client has NOT agreed to
 * marketing.
 */
@Service
public class ClientImport {

    public static final int MAX_ROWS = 5000;

    /** One mapped row as the hub sends it. Any field may be missing. */
    public record Row(String name, String firstName, String lastName, String phone, String email, String birthday,
            String note, String tags) {}

    /** What happens to row {@code row} (1-based, as in the file). */
    public record Outcome(int row, String status, String reason, String name, String phone, String email,
            String matchedName) {}

    public record Plan(List<Outcome> rows, Map<String, Integer> counts) {}

    static final String NEW = "NEW", MERGE = "MERGE_EXISTING", MERGE_IN_FILE = "MERGE_IN_FILE", ERROR = "ERROR";

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Map<String, String[]> DIAL = Map.of(   // country -> {dial code, national digits}
            "AZ", new String[] {"994", "9"}, "PL", new String[] {"48", "9"}, "TR", new String[] {"90", "10"},
            "GE", new String[] {"995", "9"}, "RU", new String[] {"7", "10"}, "UA", new String[] {"380", "9"},
            "KZ", new String[] {"7", "10"}, "DE", new String[] {"49", "10"}, "GB", new String[] {"44", "10"},
            "US", new String[] {"1", "10"});

    private final JdbcTemplate jdbc;

    public ClientImport(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A normalised row (null fields = absent). */
    record Clean(String first, String last, String phone, String email, LocalDate birthday, String note) {}

    private record Existing(long id, String name, String phone, String email) {}

    public Plan plan(long businessId, List<Row> rows) {
        return classify(businessId, rows).plan();
    }

    private record Classified(Plan plan, List<Clean> clean, List<Integer> target, Map<Integer, Long> existingOf) {}

    private Classified classify(long businessId, List<Row> rows) {
        if (rows == null || rows.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No rows");
        if (rows.size() > MAX_ROWS) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "At most " + MAX_ROWS + " rows per import");
        }
        String country = jdbc.query("SELECT COALESCE(NULLIF(country_code, ''), 'AZ') FROM businesses WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : "AZ", businessId);
        Map<String, Existing> byEmail = new HashMap<>(), byPhone = new HashMap<>();
        jdbc.query("SELECT id, TRIM(first_name || ' ' || COALESCE(last_name, '')) AS name, phone, email FROM clients "
                + "WHERE business_id = ? AND COALESCE(status, 'ACTIVE') <> 'DELETED' ORDER BY id", rs -> {
                    Existing e = new Existing(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4));
                    if (e.email() != null && !e.email().isBlank()) byEmail.putIfAbsent(e.email().trim().toLowerCase(Locale.ROOT), e);
                    String d = digits(e.phone());
                    if (d.length() >= 7) byPhone.putIfAbsent(d, e);
                }, businessId);

        List<Outcome> out = new ArrayList<>();
        List<Clean> clean = new ArrayList<>();
        List<Integer> target = new ArrayList<>();          // row -> index of the row it merges into (or itself)
        Map<Integer, Long> existingOf = new HashMap<>();   // row -> existing client id
        Map<String, Integer> seenEmail = new HashMap<>(), seenPhone = new HashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String s : List.of(NEW, MERGE, MERGE_IN_FILE, ERROR)) counts.put(s, 0);

        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            Clean c;
            String error;
            try {
                c = clean(r, country);
                error = c.first() == null ? "Name is missing" : null;
            } catch (IllegalArgumentException bad) {
                c = null;
                error = bad.getMessage();
            }
            clean.add(c);
            target.add(i);
            if (error != null) {
                out.add(new Outcome(i + 1, ERROR, error, str(r == null ? null : r.name()), r == null ? null : r.phone(),
                        r == null ? null : r.email(), null));
                counts.merge(ERROR, 1, Integer::sum);
                continue;
            }
            String pd = c.phone() == null ? null : digits(c.phone());
            Existing ex = c.email() != null ? byEmail.get(c.email()) : null;
            if (ex == null && pd != null) ex = byPhone.get(pd);
            Integer earlier = c.email() != null ? seenEmail.get(c.email()) : null;
            if (earlier == null && pd != null) earlier = seenPhone.get(pd);
            String name = (c.first() + " " + (c.last() == null ? "" : c.last())).trim();
            if (ex != null) {
                existingOf.put(i, ex.id());
                out.add(new Outcome(i + 1, MERGE, null, name, c.phone(), c.email(), ex.name()));
                counts.merge(MERGE, 1, Integer::sum);
            } else if (earlier != null) {
                target.set(i, earlier);
                out.add(new Outcome(i + 1, MERGE_IN_FILE, "Same as row " + (earlier + 1), name, c.phone(), c.email(),
                        out.get(earlier).name()));
                counts.merge(MERGE_IN_FILE, 1, Integer::sum);
            } else {
                out.add(new Outcome(i + 1, NEW, null, name, c.phone(), c.email(), null));
                counts.merge(NEW, 1, Integer::sum);
            }
            if (c.email() != null) seenEmail.putIfAbsent(c.email(), target.get(i));
            if (pd != null) seenPhone.putIfAbsent(pd, target.get(i));
        }
        return new Classified(new Plan(out, counts), clean, target, existingOf);
    }

    /** Applies the plan: new clients in one batch, merges fill only empty fields. */
    @Transactional
    public Plan run(long businessId, List<Row> rows) {
        Classified c = classify(businessId, rows);
        List<Outcome> out = c.plan().rows();
        // Fold in-file duplicates into the row they repeat (first row wins, gaps are filled).
        Map<Integer, Clean> merged = new LinkedHashMap<>();
        for (int i = 0; i < out.size(); i++) {
            if (ERROR.equals(out.get(i).status())) continue;
            int t = c.target().get(i);
            merged.merge(t, c.clean().get(i), ClientImport::fill);
        }
        List<Object[]> inserts = new ArrayList<>();
        for (Map.Entry<Integer, Clean> e : merged.entrySet()) {
            Clean k = e.getValue();
            Long existing = c.existingOf().get(e.getKey());
            if (existing != null) {
                jdbc.update("UPDATE clients SET "
                        + "email = COALESCE(NULLIF(TRIM(email), ''), ?), "
                        + "phone = COALESCE(NULLIF(TRIM(phone), ''), ?), "
                        + "birthday = COALESCE(birthday, ?), "
                        + "notes = CASE WHEN ?::text IS NULL THEN notes WHEN COALESCE(notes, '') = '' THEN ? "
                        + "ELSE notes || E'\\n' || ? END, updated_at = NOW() WHERE id = ? AND business_id = ?",
                        k.email(), k.phone(), k.birthday(), k.note(), k.note(), k.note(), existing, businessId);
            } else {
                inserts.add(new Object[] {businessId, k.first(), k.last(), k.email(), k.phone(), k.birthday(), k.note()});
            }
        }
        if (!inserts.isEmpty()) {
            // An imported client has not agreed to marketing (AC 4).
            jdbc.batchUpdate("INSERT INTO clients (business_id, first_name, last_name, email, phone, birthday, notes, "
                    + "status, allow_marketing_emails, allow_sms_notifications, created_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', false, false, NOW(), NOW())", inserts);
        }
        return c.plan();
    }

    private static Clean fill(Clean a, Clean b) {
        String note = a.note() == null ? b.note() : b.note() == null ? a.note() : a.note() + "\n" + b.note();
        return new Clean(a.first(), a.last() != null ? a.last() : b.last(), a.phone() != null ? a.phone() : b.phone(),
                a.email() != null ? a.email() : b.email(), a.birthday() != null ? a.birthday() : b.birthday(), note);
    }

    static Clean clean(Row r, String country) {
        if (r == null) throw new IllegalArgumentException("Empty row");
        String first = str(r.firstName()), last = str(r.lastName());
        if (first == null && str(r.name()) != null) {
            String[] parts = str(r.name()).split("\\s+", 2);
            first = parts[0];
            last = last != null ? last : parts.length > 1 ? parts[1] : null;
        }
        String email = str(r.email());
        if (email != null) {
            email = email.toLowerCase(Locale.ROOT);
            if (!EMAIL.matcher(email).matches()) throw new IllegalArgumentException("Invalid e-mail: " + email);
        }
        String phone = str(r.phone()) == null ? null : e164(r.phone(), country);
        if (first == null && phone == null && email == null) throw new IllegalArgumentException("Row has no name, phone or e-mail");
        LocalDate birthday = str(r.birthday()) == null ? null : birthday(r.birthday().trim());
        String note = str(r.note());
        String tags = str(r.tags());
        if (tags != null) note = (note == null ? "" : note + "\n") + "Tags: " + tags;
        return new Clean(cap(first, 100), cap(last, 100), phone, cap(email, 255), birthday, note);
    }

    /** E.164 with the salon's country as the default; throws on something that is not a phone. */
    static String e164(String raw, String country) {
        String t = raw.trim();
        String d = digits(t);
        String[] dial = DIAL.getOrDefault(country == null ? "AZ" : country.toUpperCase(Locale.ROOT), DIAL.get("AZ"));
        String full;
        if (t.startsWith("+")) full = d;
        else if (d.startsWith("00")) full = d.substring(2);
        else if (d.startsWith(dial[0]) && d.length() >= dial[0].length() + Integer.parseInt(dial[1])) full = d;
        else if (d.startsWith("0")) full = dial[0] + d.substring(1);
        else full = dial[0] + d;
        if (full.length() < 8 || full.length() > 15) throw new IllegalArgumentException("Invalid phone: " + raw.trim());
        return "+" + full;
    }

    private static final List<DateTimeFormatter> DATES = List.of(DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("d.M.uuuu"), DateTimeFormatter.ofPattern("d/M/uuuu"),
            DateTimeFormatter.ofPattern("d-M-uuuu"), DateTimeFormatter.ofPattern("uuuu/M/d"));

    static LocalDate birthday(String s) {
        if (s.matches("\\d{4,5}(\\.0+)?")) {   // an Excel serial date that reached us as a number
            int serial = (int) Double.parseDouble(s);
            if (serial > 0 && serial < 80000) return LocalDate.of(1899, 12, 30).plusDays(serial);
        }
        String day = s.length() > 10 && s.charAt(10) == 'T' ? s.substring(0, 10) : s;
        for (DateTimeFormatter f : DATES) {
            try {
                LocalDate d = LocalDate.parse(day, f);
                if (d.getYear() < 1900 || d.isAfter(LocalDate.now())) break;
                return d;
            } catch (DateTimeParseException ignore) {
                // next format
            }
        }
        throw new IllegalArgumentException("Invalid birthday: " + s);
    }

    private static String digits(String s) {
        return s == null ? "" : s.replaceAll("[^0-9]", "");
    }

    private static String str(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String cap(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
