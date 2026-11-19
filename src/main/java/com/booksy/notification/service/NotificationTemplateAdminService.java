package com.booksy.notification.service;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Admin editor for the booking emails' wording: confirmation, reminder, cancellation, in
 * az / en / ru. Only the keys listed here can be edited, each with the meaning of its
 * {0}, {1}… variables, so an operator cannot reach (or break) any other text. A language
 * with no row keeps the text bundled with the code; "reset" deletes the row.
 */
@Service
public class NotificationTemplateAdminService {

    static final List<String> LOCALES = List.of("az", "en", "ru");
    static final int MAX_LEN = 2000;
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d+)}");

    /** What each variable means, in order. */
    record Def(String key, String group, String label, List<String> vars, List<String> sample) {}

    private static final List<String> SUBJECT_VARS = List.of("service", "date");
    private static final List<String> SUBJECT_SAMPLE = List.of("Saç boyama", "25 Noyabr");
    private static final List<String> HEAD_VARS = List.of("first name", "day", "time (with suffix)", "time");
    private static final List<String> HEAD_SAMPLE = List.of("Aysel", "sabah", "14:30-da", "14:30");
    private static final List<String> HEAD_ANON_VARS = List.of("day", "time (with suffix)", "time");
    private static final List<String> HEAD_ANON_SAMPLE = List.of("sabah", "14:30-da", "14:30");
    private static final List<String> SALON_VAR = List.of("salon");
    private static final List<String> SALON_SAMPLE = List.of("Salon Lale");
    private static final List<String> NONE = List.of();

    static final List<Def> CATALOGUE;

    static {
        List<Def> d = new ArrayList<>();
        d.add(new Def("booking.confirmed.subject", "confirmed", "Subject", SUBJECT_VARS, SUBJECT_SAMPLE));
        d.add(new Def("booking.confirmed.body", "confirmed", "Plain text (SMS, push, text part)",
                List.of("client", "service", "staff", "date", "start", "end", "price", "salon"),
                List.of("Aysel", "Saç boyama", "Nigar", "25 Noyabr", "14:30", "15:30", "40.00 AZN", "Salon Lale")));
        d.add(new Def("booking.reminder.subject", "reminder", "Subject", SUBJECT_VARS, SUBJECT_SAMPLE));
        d.add(new Def("booking.reminder.body", "reminder", "Plain text (SMS, push, text part)",
                List.of("client", "service", "staff", "date", "start", "end", "salon"),
                List.of("Aysel", "Saç boyama", "Nigar", "25 Noyabr", "14:30", "15:30", "Salon Lale")));
        d.add(new Def("booking.cancelled.subject", "cancelled", "Subject", SUBJECT_VARS, SUBJECT_SAMPLE));
        d.add(new Def("booking.cancelled.body", "cancelled", "Plain text (SMS, push, text part)",
                List.of("client", "service", "date", "start", "end"),
                List.of("Aysel", "Saç boyama", "25 Noyabr", "14:30", "15:30")));
        for (String k : List.of("confirmed", "reminder", "cancelled")) {
            d.add(new Def("email." + k + ".eyebrow", k, "Small label above the headline", NONE, NONE));
            d.add(new Def("email." + k + ".headline", k, "Headline (named customer)", HEAD_VARS, HEAD_SAMPLE));
            d.add(new Def("email." + k + ".headline.anon", k, "Headline (no name)", HEAD_ANON_VARS, HEAD_ANON_SAMPLE));
            d.add(new Def("email." + k + ".lead.anon", k, "Intro line", SALON_VAR, SALON_SAMPLE));
            d.add(new Def("email." + k + ".preheader", k, "Inbox preview line", SALON_VAR, SALON_SAMPLE));
        }
        CATALOGUE = List.copyOf(d);
    }

    private final JdbcTemplate jdbc;
    private final MessageSource messages;
    private final MessageOverrides overrides;

    public NotificationTemplateAdminService(JdbcTemplate jdbc, MessageSource messages, MessageOverrides overrides) {
        this.jdbc = jdbc;
        this.messages = messages;
        this.overrides = overrides;
    }

    public List<Map<String, Object>> list() {
        Map<String, String> custom = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT msg_key, locale, text FROM message_overrides")) {
            custom.put(r.get("msg_key") + "|" + r.get("locale"), String.valueOf(r.get("text")));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Def def : CATALOGUE) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", def.key());
            row.put("group", def.group());
            row.put("label", def.label());
            row.put("variables", def.vars());
            row.put("sample", def.sample());
            Map<String, Object> langs = new LinkedHashMap<>();
            for (String l : LOCALES) {
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("default", bundled(def.key(), l));
                one.put("custom", custom.get(def.key() + "|" + l));
                langs.put(l, one);
            }
            row.put("texts", langs);
            out.add(row);
        }
        return out;
    }

    public Map<String, Object> preview(String key, String text) {
        Def def = def(key);
        String clean = validate(def, text);
        return Map.of("rendered", render(clean, def.sample().toArray()));
    }

    public void save(String actor, String key, String locale, String text) {
        Def def = def(key);
        String l = locale(locale);
        String clean = validate(def, text);
        jdbc.update("INSERT INTO message_overrides (msg_key, locale, text, updated_by) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT (msg_key, locale) DO UPDATE SET text = EXCLUDED.text, updated_by = EXCLUDED.updated_by, "
                + "updated_at = NOW()", def.key(), l, clean, actor);
        overrides.evict();
        audit(actor, "template.save", def.key() + "|" + l, clean.length() > 200 ? clean.substring(0, 200) : clean);
    }

    public void reset(String actor, String key, String locale) {
        Def def = def(key);
        String l = locale(locale);
        jdbc.update("DELETE FROM message_overrides WHERE msg_key = ? AND locale = ?", def.key(), l);
        overrides.evict();
        audit(actor, "template.reset", def.key() + "|" + l, "Back to the bundled text");
    }

    private String bundled(String key, String lang) {
        try {
            return messages.getMessage(key, null, null, Locale.forLanguageTag(lang));
        } catch (Exception ex) {
            return null;
        }
    }

    private static Def def(String key) {
        return CATALOGUE.stream().filter(d -> d.key().equals(key)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "This text cannot be edited"));
    }

    private static String locale(String l) {
        String v = l == null ? "" : l.trim().toLowerCase(Locale.ROOT);
        if (!LOCALES.contains(v)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Language must be az, en or ru");
        return v;
    }

    /** Plain text only, known variables only, short, and it must render. */
    static String validate(Def def, String text) {
        String t = text == null ? "" : text.replace("\r\n", "\n").strip();
        if (t.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The text is empty; use Reset to go back to the default");
        if (t.length() > MAX_LEN) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Too long (" + MAX_LEN + " characters at most)");
        if (t.indexOf('<') >= 0 || t.indexOf('>') >= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No markup: write plain text");
        Matcher m = PLACEHOLDER.matcher(t);
        while (m.find()) {
            if (Integer.parseInt(m.group(1)) >= def.vars().size()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "{" + m.group(1) + "} is not available here. Available: "
                        + variableHelp(def));
            }
        }
        try {
            render(t, def.sample().toArray());
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unbalanced { } in the text");
        }
        return t;
    }

    static String variableHelp(Def def) {
        if (def.vars().isEmpty()) return "none";
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < def.vars().size(); i++) parts.add("{" + i + "} " + def.vars().get(i));
        return String.join(", ", parts);
    }

    private static String render(String text, Object[] args) {
        return args.length == 0 ? text : new MessageFormat(text.replace("'", "''"), Locale.ROOT).format(args);
    }

    private void audit(String actor, String action, String target, String detail) {
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) "
                    + "VALUES (?, ?, 'message_override', ?, ?)", actor, action, target, detail);
        } catch (Exception ignored) {
            // an audit write never fails the edit
        }
    }
}
