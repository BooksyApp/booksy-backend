package com.booksy.notification.service;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a notification's plain text into a branded HTML email in the public site's design.
 *
 * Every email went out as bare text: no brand, long raw links. The texts stay as they are
 * (they are also the text/plain part); this lays them out in the site's own tokens — ink
 * #111827 on #f9fafb, the violet #7c3aed wordmark and eyebrow, the near-black #0b0f19
 * button with a 14px radius, Plus Jakarta Sans — under an illustration chosen by the kind
 * of email. The illustration is attached inline (CID), so mail clients that block remote
 * images still show it. Tables and inline styles, because that is what email renders.
 */
final class EmailTemplate {

    private EmailTemplate() {}

    /** Which illustration and eyebrow an email gets; the PNG is /email/{image}.png. */
    enum Kind {
        RESET("reset", "Your account"),
        INVITE("invite", "Team invitation"),
        BOOKING("booking", "Booking confirmed"),
        RESCHEDULED("booking", "Booking moved"),
        CANCELLED("cancel", "Booking cancelled"),
        REMINDER("reminder", "Reminder"),
        CAMPAIGN("campaign", "From your salon"),
        GENERIC("generic", "booqi");

        final String image;
        final String eyebrow;

        Kind(String image, String eyebrow) {
            this.image = image;
            this.eyebrow = eyebrow;
        }
    }

    static final String HERO_CID = "booqi-hero";

    private static final String INK = "#111827";
    private static final String BODY = "#374151";
    private static final String MUTED = "#6b7280";
    private static final String ACCENT = "#7c3aed";
    private static final String CTA = "#0b0f19";
    private static final String LINE = "#e5e7eb";
    private static final String SURFACE = "#f9fafb";
    private static final String FONT =
            "'Plus Jakarta Sans',-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif";

    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\"]+");
    private static final Pattern URL_LINE = Pattern.compile("^\\s*(https?://\\S+)\\s*$");

    static Kind kindOf(String subject, String text) {
        String s = (subject == null ? "" : subject).toLowerCase(Locale.ROOT);
        String t = text == null ? "" : text;
        if (t.contains("reset-password") || s.contains("password")) return Kind.RESET;
        if (t.contains("accept-invite") || s.contains("invited you")) return Kind.INVITE;
        if (s.contains("cancel")) return Kind.CANCELLED;
        if (s.contains("reminder")) return Kind.REMINDER;
        if (s.contains("reschedul") || s.contains("moved")) return Kind.RESCHEDULED;
        if (s.contains("booking") || s.contains("confirmed") || s.contains("appointment")) return Kind.BOOKING;
        if (t.contains("/profile") && t.toLowerCase(Locale.ROOT).contains("stop these emails")) return Kind.CAMPAIGN;
        return Kind.GENERIC;
    }

    static String html(String subject, String text) {
        return html(subject, text, kindOf(subject, text));
    }

    static String html(String subject, String text, Kind kind) {
        String title = subject == null || subject.isBlank() ? "booqi" : subject;
        StringBuilder body = new StringBuilder();
        for (String paragraph : (text == null ? "" : text.replace("\r\n", "\n")).split("\n\\s*\n")) {
            if (paragraph.isBlank()) continue;
            StringBuilder p = new StringBuilder();
            for (String line : paragraph.split("\n")) {
                Matcher alone = URL_LINE.matcher(line);
                if (alone.matches() && !isSmallLink(alone.group(1))) {
                    flush(body, p);
                    body.append(button(alone.group(1)));
                    continue;
                }
                String trimmed = line.trim();
                if ("—".equals(trimmed) || "--".equals(trimmed)) {
                    flush(body, p);
                    body.append("<div style=\"border-top:1px solid ").append(LINE).append(";margin:8px 0 20px;\"></div>");
                    continue;
                }
                if ("— booqi".equals(trimmed) || "—booqi".equals(trimmed)) continue; // the footer signs it
                if (p.length() > 0) p.append("<br>");
                p.append(linkify(escape(line)));
            }
            flush(body, p);
        }

        return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"color-scheme\" content=\"light\"><meta name=\"supported-color-schemes\" content=\"light\">"
                + "<link href=\"https://fonts.googleapis.com/css2?family=Plus+Jakarta+Sans:wght@400;600;700;800&display=swap\" rel=\"stylesheet\">"
                + "<title>" + escape(title) + "</title></head>"
                + "<body style=\"margin:0;padding:0;background:" + SURFACE + ";-webkit-font-smoothing:antialiased;\">"
                // Preheader: the line inbox lists show after the subject.
                + "<div style=\"display:none;max-height:0;overflow:hidden;opacity:0;\">" + escape(preheader(text)) + "</div>"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"background:" + SURFACE + ";\">"
                + "<tr><td align=\"center\" style=\"padding:32px 12px 40px;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"max-width:600px;\">"
                // Wordmark
                + "<tr><td style=\"padding:0 4px 20px;font-family:" + FONT + ";font-size:28px;font-weight:800;"
                + "letter-spacing:-0.8px;color:" + ACCENT + ";\">booqi</td></tr>"
                // Card
                + "<tr><td style=\"background:#ffffff;border:1px solid " + LINE + ";border-radius:20px;overflow:hidden;\">"
                + "<img src=\"cid:" + HERO_CID + "\" width=\"600\" alt=\"\" style=\"display:block;width:100%;max-width:600px;height:auto;"
                + "border:0;border-radius:20px 20px 0 0;\">"
                + "<div style=\"padding:32px 32px 28px;font-family:" + FONT + ";\">"
                + "<div style=\"font-size:11px;font-weight:700;letter-spacing:0.12em;text-transform:uppercase;color:" + ACCENT + ";\">"
                + escape(kind.eyebrow) + "</div>"
                + "<h1 style=\"margin:8px 0 20px;font-size:26px;line-height:1.25;font-weight:700;letter-spacing:-0.4px;color:" + INK + ";\">"
                + escape(title) + "</h1>"
                + "<div style=\"font-size:15px;line-height:1.65;color:" + BODY + ";\">" + body + "</div>"
                + "</div></td></tr>"
                // Footer
                + "<tr><td align=\"center\" style=\"padding:24px 16px 0;font-family:" + FONT + ";font-size:12px;line-height:1.6;color:" + MUTED + ";\">"
                + "<span style=\"font-weight:700;color:" + INK + ";\">booqi</span> &middot; Book a salon near you<br>"
                + "You are getting this because of your booqi account or a booking you made."
                + "</td></tr></table></td></tr></table></body></html>";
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

    private static void flush(StringBuilder body, StringBuilder p) {
        if (p.length() == 0) return;
        body.append("<p style=\"margin:0 0 16px;\">").append(p).append("</p>");
        p.setLength(0);
    }

    /** Preferences / unsubscribe links stay a small link, not a call to action. */
    private static boolean isSmallLink(String url) {
        return url.contains("/profile") || url.contains("unsubscribe");
    }

    private static String button(String url) {
        String safe = escape(url);
        return "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" style=\"margin:8px 0 12px;\"><tr>"
                + "<td style=\"border-radius:14px;background:" + CTA + ";\">"
                + "<a href=\"" + safe + "\" style=\"display:inline-block;padding:15px 28px;font-family:" + FONT + ";"
                + "font-size:15px;font-weight:700;color:#ffffff;text-decoration:none;border-radius:14px;\">"
                + escape(labelFor(url)) + "</a></td></tr></table>"
                + "<p style=\"margin:0 0 20px;font-size:12px;line-height:1.5;color:" + MUTED + ";word-break:break-all;\">"
                + "Button not working? Paste this into your browser:<br>"
                + "<a href=\"" + safe + "\" style=\"color:" + ACCENT + ";text-decoration:none;\">" + safe + "</a></p>";
    }

    static String labelFor(String url) {
        if (url.contains("reset-password")) return "Set a new password";
        if (url.contains("accept-invite")) return "Join the team";
        if (url.contains("/activity")) return "View your booking";
        if (url.contains("/salon/")) return "Book again";
        if (url.contains("/manage")) return "Open booqi";
        return "Open";
    }

    private static String linkify(String escapedLine) {
        Matcher m = URL.matcher(escapedLine);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String u = m.group();
            m.appendReplacement(out, Matcher.quoteReplacement(
                    "<a href=\"" + u + "\" style=\"color:" + ACCENT + ";text-decoration:none;font-weight:600;\">" + u + "</a>"));
        }
        m.appendTail(out);
        return out.toString();
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
