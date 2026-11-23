package com.booksy.growth.lead;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/**
 * The salon's confirmation email: classpath templates {@code email/lead-confirmation/email.az.html|.txt}
 * with {{tokens}}. Token values are untrusted user input: HTML-escaped in the HTML part, stripped of
 * control characters (CR/LF included) in the text part and the subject.
 */
@Component
public class LeadConfirmationRenderer {

    public record Rendered(String subject, String html, String text) {}

    private static final Pattern TOKEN = Pattern.compile("\\{\\{(\\w+)}}");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
    /** One language only (Azerbaijani), whatever the applicant's form locale. Replace the two template files to restyle. */
    static final String SUBJECT = "Adınız artıq kartdadır: İlk 20 müraciətiniz çatdı";
    private static final String TEMPLATE = "/email/lead-confirmation/email.az.";

    public Rendered render(SalonLead l) {
        Map<String, String> values = new HashMap<>();
        values.put("salonName", l.salonName());
        values.put("contactName", l.contactName());
        values.put("email", l.email());
        values.put("phone", l.phone());
        values.put("address", l.address());
        ZonedDateTime when = (l.createdAt() == null ? java.time.Instant.now() : l.createdAt()).atZone(ZoneId.of("Asia/Baku"));
        values.put("submittedAt", WHEN.format(when));
        values.put("year", String.valueOf(ZonedDateTime.now(ZoneId.of("Asia/Baku")).getYear()));
        return new Rendered(SUBJECT, fill(load("html"), values, true), fill(load("txt"), values, false));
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
        String c = v == null ? "" : v.replaceAll("\\p{Cntrl}+", " ").strip();
        return c.isEmpty() ? "-" : c;
    }

    private static String load(String ext) {
        try (InputStream in = LeadConfirmationRenderer.class.getResourceAsStream(TEMPLATE + ext)) {
            if (in == null) throw new IllegalStateException("Missing template email.az." + ext);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
