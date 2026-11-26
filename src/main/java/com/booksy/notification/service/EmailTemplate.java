package com.booksy.notification.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.booksy.notification.email.EmailHtml;

/**
 * Lays out an email that exists only as plain text — a platform broadcast an admin typed,
 * or a log row written before emails were rendered with their HTML — in the same booqi
 * design as every other email ({@link EmailHtml}).
 *
 * Paragraphs stay paragraphs; a link alone on its line becomes the button (the first) or a
 * text link (the rest); a preferences/unsubscribe link goes to the footer.
 */
final class EmailTemplate {

    private EmailTemplate() {}

    private static final Pattern URL_LINE = Pattern.compile("^\\s*(https?://\\S+)\\s*$");
    private static final Pattern TRAILING_URL = Pattern.compile("^(.*?)(https?://\\S+)\\s*$");

    static String html(String subject, String text) {
        return html(subject, text, null);
    }

    static String html(String subject, String text, String siteUrl) {
        return html(subject, text, siteUrl, "en", new EmailHtml.Footer(
                "You are getting this because of your booqi account or a booking you made.",
                "Questions? Write to", "support@getbooqi.tech", "Email preferences", null, null, null), "Open");
    }

    /** The same, in the recipient's language: {@code footer} and {@code openLabel} come translated. */
    static String html(String subject, String text, String siteUrl, String lang, EmailHtml.Footer footer,
                       String openLabel) {
        String title = subject == null || subject.isBlank() ? "booqi" : subject;
        String logo = siteUrl == null || siteUrl.isBlank() ? null : siteUrl.replaceAll("/+$", "") + "/brand/email-logo.png";
        EmailHtml.Doc doc = EmailHtml.doc(lang, title, preheader(text), logo).hero(title, null);
        String unsubscribe = null;
        boolean buttonUsed = false;
        List<EmailHtml.Link> links = new ArrayList<>();
        for (String paragraph : (text == null ? "" : text.replace("\r\n", "\n")).split("\n\\s*\n")) {
            if (paragraph.isBlank()) continue;
            StringBuilder p = new StringBuilder();
            for (String line : paragraph.split("\n")) {
                String trimmed = line.trim();
                if ("—".equals(trimmed) || "--".equals(trimmed) || "— booqi".equals(trimmed) || "—booqi".equals(trimmed)) {
                    continue; // the footer signs it
                }
                Matcher alone = URL_LINE.matcher(line);
                Matcher trailing = TRAILING_URL.matcher(trimmed);
                String url = alone.matches() ? alone.group(1) : trailing.matches() ? trailing.group(2) : null;
                if (url != null && isSmallLink(url)) {
                    unsubscribe = url;
                    continue; // the footer carries it, with the sentence that explains it
                }
                if (alone.matches()) {
                    flush(doc, p);
                    if (!buttonUsed) {
                        doc.button(labelFor(url, openLabel), url);
                        buttonUsed = true;
                    } else {
                        links.add(new EmailHtml.Link(labelFor(url, openLabel), url));
                    }
                    continue;
                }
                if (p.length() > 0) p.append('\n');
                p.append(line);
            }
            flush(doc, p);
        }
        doc.links(links);
        doc.footer(new EmailHtml.Footer(footer.reason(), footer.contactLine(), footer.contactEmail(),
                footer.unsubscribeLabel(), unsubscribe, footer.tagline(), footer.legal()));
        return doc.html();
    }

    private static void flush(EmailHtml.Doc doc, StringBuilder p) {
        if (p.length() == 0) return;
        doc.paragraph(p.toString());
        p.setLength(0);
    }

    private static String preheader(String text) {
        if (text == null) return "";
        for (String line : text.split("\n")) {
            String l = line.trim();
            if (!l.isEmpty() && !l.startsWith("Hi ") && !URL_LINE.matcher(l).matches()) {
                return l.length() > 120 ? l.substring(0, 120) : l;
            }
        }
        return "";
    }

    /** Preferences / unsubscribe links stay a small footer link, not a call to action. */
    private static boolean isSmallLink(String url) {
        return url.contains("/profile") || url.contains("unsubscribe");
    }

    static String labelFor(String url) {
        return labelFor(url, "Open");
    }

    /** English names for the links we know; anything else (in the recipient's language) "Open". */
    static String labelFor(String url, String open) {
        if (!"Open".equals(open)) return open;
        if (url.contains("reset-password")) return "Set a new password";
        if (url.contains("accept-invite")) return "Join the team";
        if (url.contains("/activity")) return "View your booking";
        if (url.contains("/salon/")) return "Book now";
        if (url.contains("/manage") || url.contains("business.")) return "Open booqi";
        return "Open";
    }
}
