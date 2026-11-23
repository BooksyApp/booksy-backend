package com.booksy.growth.lead;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/**
 * The salon's confirmation email: classpath templates {@code email/lead-confirmation/<locale>.html|.txt}
 * with {{tokens}}. Token values are untrusted user input: HTML-escaped in the HTML part, stripped of
 * control characters (CR/LF included) in the text part and the subject.
 */
@Component
public class LeadConfirmationRenderer {

    public record Rendered(String subject, String html, String text) {}

    static final Set<String> LOCALES = Set.of("az", "en", "ru");
    private static final Pattern TOKEN = Pattern.compile("\\{\\{(\\w+)}}");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
    private static final Map<String, String> SUBJECTS = Map.of(
            "az", "Müraciətiniz qəbul olundu ✓ booqi",
            "en", "Your application is received ✓ booqi",
            "ru", "Ваша заявка принята ✓ booqi");

    public Rendered render(SalonLead l) {
        String loc = l.locale() != null && LOCALES.contains(l.locale()) ? l.locale() : "az";
        Map<String, String> values = new HashMap<>();
        values.put("salonName", l.salonName());
        values.put("contactName", l.contactName());
        values.put("email", l.email());
        values.put("phone", l.phone());
        values.put("address", l.address());
        ZonedDateTime when = (l.createdAt() == null ? java.time.Instant.now() : l.createdAt()).atZone(ZoneId.of("Asia/Baku"));
        values.put("submittedAt", WHEN.format(when));
        values.put("year", String.valueOf(when.getYear()));
        return new Rendered(SUBJECTS.get(loc), fill(load(loc, "html"), values, true), fill(load(loc, "txt"), values, false));
    }

    static String fill(String template, Map<String, String> values, boolean html) {
        Matcher m = TOKEN.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String v = clean(values.get(m.group(1)));
            m.appendReplacement(out, Matcher.quoteReplacement(html ? HtmlUtils.htmlEscape(v, "UTF-8") : v));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** No control characters at all (CR/LF would allow header injection if a value reached a header). */
    static String clean(String v) {
        return v == null ? "" : v.replaceAll("\\p{Cntrl}+", " ").strip();
    }

    private static String load(String locale, String ext) {
        try (InputStream in = LeadConfirmationRenderer.class.getResourceAsStream("/email/lead-confirmation/" + locale + "." + ext)) {
            if (in == null) throw new IllegalStateException("Missing template " + locale + "." + ext);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
