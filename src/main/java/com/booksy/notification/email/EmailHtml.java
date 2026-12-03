package com.booksy.notification.email;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * booqi's one email layout.
 *
 * Written like a letter, not a dashboard: white page, one left-aligned 560px column, the
 * salon's own cover photo at the top (or a quiet tinted block with its initial), one short
 * violet rule, a single strong headline in the brand voice, a plain details table with
 * quiet labels and hairlines, one confident button, and the small booqi mark only in the
 * footer. No boxes, pills, dots or coloured panels. Spacing is on an 8px grid.
 *
 * Email-client rules: nested tables, inline styles, a VML button for Outlook, no web fonts
 * (Plus Jakarta Sans named first, the system stack after it). Dark mode: Apple Mail and
 * Outlook get explicit colours through classes; Gmail's own inversion stays legible because
 * nothing relies on a white-on-transparent image.
 *
 * Every piece also writes its plain-text twin, so text/plain says the same thing.
 */
public final class EmailHtml {

    static final String INK = "#1D1730";
    static final String BODY = "#4A4358";
    static final String MUTED = "#7A7186";
    static final String BRAND = "#6F52ED";
    static final String BRAND_SOFT = "#F4F1FF";
    static final String LINE = "#ECE7F0";
    static final String DANGER = "#B42318";
    static final String PAGE = "#FFFFFF";
    static final String FONT =
            "'Plus Jakarta Sans',-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,'Helvetica Neue',Helvetica,Arial,sans-serif";

    private static final Pattern HEX = Pattern.compile("^#[0-9a-fA-F]{6}$");

    private EmailHtml() {}

    /** One service line. {@code struck}: cancelled, shown crossed out with a quiet note. */
    public record Item(String name, String meta, String price, boolean struck, String struckLabel) {
        public Item(String name, String meta, String price) {
            this(name, meta, price, false, null);
        }
    }

    public record Row(String label, String value) {}

    public record Link(String label, String url) {}

    /** Labels for the details table, in the email's language. */
    public record Labels(String when, String where, String services, String total) {}

    /**
     * The details table. {@code when}: "Çərşənbə axşamı, 17 noyabr"; {@code timeLine}:
     * "10:00 – 11:30 · 1 saat 30 dəq". Any part may be null and is then left out.
     */
    public record Summary(Labels labels, String when, String timeLine, String salonName, String salonAddress,
                          List<Item> items, String total, String payNote) {}

    public record Footer(String reason, String contactLine, String contactEmail, String unsubscribeLabel,
                         String unsubscribeUrl, String tagline, String legal) {}

    public static Doc doc(String lang, String title, String preheader, String logoUrl) {
        return new Doc(lang, title, preheader, logoUrl);
    }

    /** A salon colour safe to put in a style attribute, or null. */
    public static String safeColor(String c) {
        return c != null && HEX.matcher(c.trim()).matches() ? c.trim() : null;
    }

    public static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    static String escLines(String s) {
        return esc(s == null ? "" : s.replace("\r\n", "\n").trim()).replace("\n", "<br>");
    }

    static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String row(String padding, String inner) {
        return "<tr><td class=\"px\" style=\"padding:" + padding + ";\">" + inner + "</td></tr>";
    }

    public static final class Doc {
        private final String lang;
        private final String title;
        private final String preheader;
        private final String logoUrl;
        private final StringBuilder html = new StringBuilder();
        private final StringBuilder text = new StringBuilder();
        private Footer footer;
        private boolean ruled;

        private Doc(String lang, String title, String preheader, String logoUrl) {
            this.lang = lang == null ? "en" : lang;
            this.title = title == null ? "booqi" : title;
            this.preheader = preheader == null ? "" : preheader;
            this.logoUrl = logoUrl;
        }

        /**
         * The salon's cover photo, rounded; without one, a soft tinted block with the salon's
         * initial in its own colour (or brand violet).
         */
        public Doc cover(String imageUrl, String salonName, String salonColor) {
            if (notBlank(imageUrl)) {
                html.append(row("40px 40px 0", "<img src=\"" + esc(imageUrl) + "\" width=\"520\" alt=\""
                        + esc(salonName) + "\" style=\"display:block;width:100%;max-width:520px;height:auto;"
                        + "border:0;border-radius:16px;font-family:" + FONT + ";font-size:14px;color:" + MUTED + ";\">"));
                return this;
            }
            if (!notBlank(salonName)) return this;
            String initial = salonName.trim().substring(0, salonName.trim().offsetByCodePoints(0, 1)).toUpperCase(
                    java.util.Locale.ROOT);
            String color = safeColor(salonColor) != null ? safeColor(salonColor) : BRAND;
            // A monogram tile, like a contact photo, rather than an empty banner.
            html.append(row("40px 40px 0",
                    "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>"
                    + "<td align=\"center\" valign=\"middle\" width=\"56\" height=\"56\" class=\"bg-soft\" style=\"width:56px;"
                    + "height:56px;background:" + BRAND_SOFT + ";border-radius:16px;font-family:" + FONT + ";font-size:24px;"
                    + "line-height:56px;font-weight:800;color:" + color + ";\">" + esc(initial) + "</td></tr></table>"));
            return this;
        }

        /** The quiet line above the headline: what this is, from whom. Muted, no colour, no dot. */
        public Doc kicker(String label) {
            if (!notBlank(label)) return this;
            rule();
            html.append(row("16px 40px 0", "<div class=\"t-muted\" style=\"font-family:" + FONT
                    + ";font-size:14px;line-height:24px;font-weight:600;color:" + MUTED + ";\">" + esc(label) + "</div>"));
            text.append(label).append("\n\n");
            return this;
        }

        /** The one accent: a short violet rule above the headline. */
        private void rule() {
            if (ruled) return;
            ruled = true;
            html.append(row("40px 40px 0", "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\">"
                    + "<tr><td width=\"32\" height=\"3\" style=\"width:32px;height:3px;line-height:3px;font-size:0;"
                    + "background:" + BRAND + ";border-radius:2px;\">&nbsp;</td></tr></table>"));
        }

        public Doc hero(String headline, String lead) {
            rule();
            if (notBlank(headline)) {
                html.append(row("8px 40px 0", "<h1 class=\"t-ink\" style=\"margin:0;font-family:" + FONT
                        + ";font-size:32px;line-height:40px;font-weight:800;letter-spacing:-0.8px;color:" + INK + ";\">"
                        + esc(headline) + "</h1>"));
                text.append(headline).append("\n\n");
            }
            if (notBlank(lead)) {
                html.append(row("16px 40px 0", "<p class=\"t-body\" style=\"margin:0;font-family:" + FONT
                        + ";font-size:16px;line-height:26px;color:" + BODY + ";\">" + escLines(lead) + "</p>"));
                text.append(lead).append("\n\n");
            }
            return this;
        }

        public Doc paragraph(String body) {
            if (!notBlank(body)) return this;
            StringBuilder p = new StringBuilder();
            for (String part : body.replace("\r\n", "\n").trim().split("\n\\s*\n")) {
                p.append("<p class=\"t-body\" style=\"margin:0 0 16px;font-family:").append(FONT)
                        .append(";font-size:16px;line-height:26px;color:").append(BODY).append(";\">")
                        .append(escLines(part)).append("</p>");
            }
            html.append(row("16px 40px 0", p.toString()));
            text.append(body.trim()).append("\n\n");
            return this;
        }

        private static String label(String l) {
            return "<td valign=\"top\" width=\"136\" class=\"lbl t-muted\" style=\"width:136px;padding:16px 16px 16px 0;"
                    + "font-family:" + FONT + ";font-size:14px;line-height:24px;color:" + MUTED + ";\">" + esc(l) + "</td>";
        }

        private static String hair() {
            return "border-top:1px solid " + LINE + ";";
        }

        /** The details: quiet labels on the left, the facts on the right, hairlines between. */
        public Doc summary(Summary s) {
            if (s == null) return this;
            Labels l = s.labels();
            String v = "font-family:" + FONT + ";font-size:16px;line-height:24px;color:" + INK + ";";
            StringBuilder t = new StringBuilder("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" "
                    + "cellspacing=\"0\" border=\"0\" style=\"border-collapse:collapse;\">");
            if (notBlank(s.when())) {
                t.append("<tr class=\"line\" style=\"").append(hair()).append("\">").append(label(l.when()))
                        .append("<td valign=\"top\" class=\"val t-ink\" style=\"padding:16px 0;").append(v)
                        .append("font-weight:700;\">").append(esc(s.when()));
                if (notBlank(s.timeLine())) {
                    t.append("<div class=\"t-body\" style=\"font-weight:400;color:").append(BODY).append(";\">")
                            .append(esc(s.timeLine())).append("</div>");
                }
                t.append("</td></tr>");
                text.append(l.when()).append(": ").append(s.when())
                        .append(notBlank(s.timeLine()) ? ", " + s.timeLine() : "").append("\n");
            }
            if (notBlank(s.salonName())) {
                t.append("<tr class=\"line\" style=\"").append(hair()).append("\">").append(label(l.where()))
                        .append("<td valign=\"top\" class=\"val t-ink\" style=\"padding:16px 0;").append(v).append("\">")
                        .append(esc(s.salonName()));
                if (notBlank(s.salonAddress())) {
                    t.append("<div class=\"t-muted\" style=\"font-size:14px;line-height:24px;color:").append(MUTED)
                            .append(";\">").append(esc(s.salonAddress())).append("</div>");
                }
                t.append("</td></tr>");
                text.append(l.where()).append(": ").append(s.salonName())
                        .append(notBlank(s.salonAddress()) ? ", " + s.salonAddress() : "").append("\n");
            }
            if (s.items() != null && !s.items().isEmpty()) {
                t.append("<tr class=\"line\" style=\"").append(hair()).append("\">").append(label(l.services()))
                        .append("<td valign=\"top\" class=\"val\" style=\"padding:8px 0;\">")
                        .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\">");
                text.append(l.services()).append(":\n");
                for (Item it : s.items()) {
                    String deco = it.struck() ? "text-decoration:line-through;color:" + MUTED + ";" : "";
                    String meta = it.struck() && notBlank(it.struckLabel())
                            ? it.struckLabel() + (notBlank(it.meta()) ? " · " + it.meta() : "") : it.meta();
                    t.append("<tr><td valign=\"top\" style=\"padding:8px 16px 8px 0;").append(v).append("\">")
                            .append("<span class=\"").append(it.struck() ? "t-muted" : "t-ink").append("\" style=\"")
                            .append(deco).append("\">").append(esc(it.name())).append("</span>");
                    if (notBlank(meta)) {
                        t.append("<div class=\"t-muted\" style=\"font-size:14px;line-height:24px;color:")
                                .append(it.struck() && notBlank(it.struckLabel()) ? DANGER : MUTED).append(";\">").append(esc(meta)).append("</div>");
                    }
                    t.append("</td><td valign=\"top\" align=\"right\" class=\"").append(it.struck() ? "t-muted" : "t-ink")
                            .append("\" style=\"padding:8px 0;white-space:nowrap;").append(v).append(deco).append("\">")
                            .append(esc(it.price() == null ? "" : it.price())).append("</td></tr>");
                    text.append(it.struck() ? "  [x] " : "  - ").append(it.name())
                            .append(notBlank(meta) ? " (" + meta + ")" : "")
                            .append(notBlank(it.price()) ? " — " + it.price() : "").append("\n");
                }
                t.append("</table></td></tr>");
            }
            if (notBlank(s.total())) {
                t.append("<tr class=\"line\" style=\"").append(hair()).append("\">").append(label(l.total()))
                        .append("<td valign=\"top\" align=\"right\" class=\"val t-ink\" style=\"padding:16px 0;").append(v)
                        .append("font-size:18px;font-weight:800;\">").append(esc(s.total()));
                if (notBlank(s.payNote())) {
                    t.append("<div class=\"t-muted\" style=\"font-size:14px;line-height:24px;font-weight:400;color:")
                            .append(MUTED).append(";\">").append(esc(s.payNote())).append("</div>");
                }
                t.append("</td></tr>");
                text.append(l.total()).append(": ").append(s.total())
                        .append(notBlank(s.payNote()) ? " (" + s.payNote() + ")" : "").append("\n");
            }
            t.append("<tr class=\"line\" style=\"").append(hair()).append("\"><td colspan=\"2\" style=\"font-size:0;line-height:0;\">&nbsp;</td></tr>");
            t.append("</table>");
            html.append(row("32px 40px 0", t.toString()));
            text.append("\n");
            return this;
        }

        /** What the salon wrote, attributed and quoted plainly. */
        public Doc note(String heading, String body) {
            if (!notBlank(body)) return this;
            html.append(row("24px 40px 0", "<div class=\"t-muted\" style=\"font-family:" + FONT
                    + ";font-size:14px;line-height:24px;color:" + MUTED + ";\">" + esc(heading) + "</div>"
                    + "<div class=\"t-ink\" style=\"margin-top:8px;font-family:" + FONT + ";font-size:16px;line-height:26px;"
                    + "color:" + INK + ";\">“" + escLines(body) + "”</div>"));
            text.append(heading).append(":\n").append(body.trim()).append("\n\n");
            return this;
        }

        /** The customer's answers to the salon's booking questions. */
        public Doc answers(String heading, List<Row> qa) {
            if (qa == null || qa.isEmpty()) return this;
            StringBuilder b = new StringBuilder("<div class=\"t-muted\" style=\"font-family:" + FONT
                    + ";font-size:14px;line-height:24px;color:" + MUTED + ";\">" + esc(heading) + "</div>");
            text.append(heading).append(":\n");
            for (Row r : qa) {
                b.append("<div class=\"t-ink\" style=\"margin-top:8px;font-family:").append(FONT)
                        .append(";font-size:16px;line-height:24px;color:").append(INK).append(";\">")
                        .append(esc(r.label())).append(" <span class=\"t-body\" style=\"color:").append(BODY)
                        .append(";\">— ").append(escLines(r.value())).append("</span></div>");
                text.append("  ").append(r.label()).append(" — ").append(r.value()).append("\n");
            }
            html.append(row("24px 40px 0", b.toString()));
            text.append("\n");
            return this;
        }

        /** A one-time code, large and spaced, easy to read and to copy. */
        public Doc code(String code) {
            if (!notBlank(code)) return this;
            html.append(row("24px 40px 0", "<div class=\"bg-soft t-ink\" style=\"display:inline-block;padding:16px 24px;"
                    + "background:" + BRAND_SOFT + ";border-radius:16px;font-family:" + FONT + ";font-size:36px;line-height:44px;"
                    + "font-weight:800;letter-spacing:10px;color:" + INK + ";\">" + esc(code) + "</div>"));
            text.append(code).append("\n\n");
            return this;
        }

        /** The one call to action. Bulletproof: VML for Outlook, a padded link everywhere else. */
        public Doc button(String label, String url) {
            if (!notBlank(label) || !notBlank(url)) return this;
            String u = esc(url);
            String l = esc(label);
            html.append(row("32px 40px 0",
                    "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" class=\"btn-table\"><tr>"
                    + "<td align=\"center\" bgcolor=\"" + BRAND + "\" style=\"border-radius:12px;background:" + BRAND + ";\">"
                    + "<!--[if mso]><v:roundrect xmlns:v=\"urn:schemas-microsoft-com:vml\" xmlns:w=\"urn:schemas-microsoft-com:office:word\" href=\""
                    + u + "\" style=\"height:56px;v-text-anchor:middle;width:280px;\" arcsize=\"22%\" stroke=\"f\" fillcolor=\""
                    + BRAND + "\"><w:anchorlock/><center style=\"color:#ffffff;font-family:Arial,sans-serif;font-size:16px;font-weight:bold;\">"
                    + l + "</center></v:roundrect><![endif]-->"
                    + "<!--[if !mso]><!-- --><a href=\"" + u + "\" class=\"btn\" target=\"_blank\" style=\"display:inline-block;"
                    + "padding:16px 32px;font-family:" + FONT + ";font-size:16px;line-height:24px;font-weight:700;"
                    + "color:#ffffff;text-decoration:none;border-radius:12px;background:" + BRAND + ";mso-hide:all;\">"
                    + l + "</a><!--<![endif]--></td></tr></table>"));
            text.append(label).append(": ").append(url).append("\n\n");
            return this;
        }

        /** One store badge: the official image, where it links, and its alt text. */
        public record Badge(String imageUrl, String url, String alt) {}

        /**
         * Official store badges as linked images side by side (table layout for Gmail and Outlook),
         * with a text-link fallback line below for clients that block images.
         */
        public Doc badges(List<Badge> badges) {
            List<Badge> ok = new ArrayList<>();
            if (badges != null) for (Badge b : badges) if (b != null && notBlank(b.url()) && notBlank(b.imageUrl())) ok.add(b);
            if (ok.isEmpty()) return this;
            StringBuilder cells = new StringBuilder();
            StringBuilder fallback = new StringBuilder();
            for (int i = 0; i < ok.size(); i++) {
                Badge b = ok.get(i);
                cells.append("<td style=\"padding:0 ").append(i < ok.size() - 1 ? "12px" : "0").append(" 8px 0;\">")
                        .append("<a href=\"").append(esc(b.url())).append("\" target=\"_blank\" style=\"text-decoration:none;\">")
                        .append("<img src=\"").append(esc(b.imageUrl())).append("\" alt=\"").append(esc(b.alt()))
                        .append("\" height=\"40\" style=\"display:block;height:40px;border:0;outline:none;\"></a></td>");
                if (i > 0) fallback.append("<span class=\"t-muted\" style=\"color:").append(MUTED).append(";\">&nbsp;&nbsp;·&nbsp;&nbsp;</span>");
                fallback.append("<a href=\"").append(esc(b.url())).append("\" target=\"_blank\" class=\"t-muted\" style=\"color:")
                        .append(MUTED).append(";text-decoration:underline;\">").append(esc(b.alt())).append("</a>");
                text.append(b.alt()).append(": ").append(b.url()).append("\n");
            }
            text.append("\n");
            html.append(row("24px 40px 0", "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>"
                    + cells + "</tr></table><div style=\"font-family:" + FONT + ";font-size:13px;line-height:20px;color:" + MUTED
                    + ";\">" + fallback + "</div>"));
            return this;
        }

        /** For one-time links (password, invitation): the address in full, for when the button fails. */
        public Doc fallbackLink(String hint, String url) {
            if (!notBlank(url)) return this;
            html.append(row("24px 40px 0", "<div class=\"t-muted\" style=\"font-family:" + FONT
                    + ";font-size:13px;line-height:20px;color:" + MUTED + ";word-break:break-all;\">" + esc(hint)
                    + "<br><a href=\"" + esc(url) + "\" class=\"t-muted\" style=\"color:" + MUTED
                    + ";text-decoration:underline;\">" + esc(url) + "</a></div>"));
            return this;
        }

        /** Secondary actions as plain text links under the button. */
        public Doc links(List<Link> links) {
            List<Link> ok = new ArrayList<>();
            if (links != null) for (Link k : links) if (k != null && notBlank(k.url()) && notBlank(k.label())) ok.add(k);
            if (ok.isEmpty()) return this;
            StringBuilder b = new StringBuilder("<div style=\"font-family:" + FONT + ";font-size:15px;line-height:24px;\">");
            for (int i = 0; i < ok.size(); i++) {
                Link k = ok.get(i);
                if (i > 0) b.append("<span class=\"t-muted\" style=\"color:").append(MUTED).append(";\">&nbsp;&nbsp;·&nbsp;&nbsp;</span>");
                b.append("<a href=\"").append(esc(k.url())).append("\" target=\"_blank\" class=\"t-ink\" style=\"color:")
                        .append(INK).append(";font-weight:600;text-decoration:underline;text-decoration-color:")
                        .append(LINE).append(";text-underline-offset:3px;white-space:nowrap;\">")
                        .append(esc(k.label())).append("</a>");
                text.append(k.label()).append(": ").append(k.url()).append("\n");
            }
            html.append(row("24px 40px 0", b.append("</div>").toString()));
            text.append("\n");
            return this;
        }

        public Doc footer(Footer f) {
            this.footer = f;
            return this;
        }

        public String text() {
            StringBuilder t = new StringBuilder(text);
            if (footer != null) {
                t.append("—\n");
                if (notBlank(footer.reason())) t.append(footer.reason()).append("\n");
                if (notBlank(footer.contactLine())) t.append(footer.contactLine()).append(" ").append(footer.contactEmail()).append("\n");
                if (notBlank(footer.unsubscribeUrl())) t.append(footer.unsubscribeLabel()).append(": ").append(footer.unsubscribeUrl()).append("\n");
                if (notBlank(footer.legal())) t.append(footer.legal()).append("\n");
            }
            return t.toString().trim();
        }

        public String html() {
            StringBuilder out = new StringBuilder(16_000);
            out.append("<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.0 Transitional//EN\" \"http://www.w3.org/TR/xhtml1/DTD/xhtml1-transitional.dtd\">")
                    .append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:v=\"urn:schemas-microsoft-com:vml\" xmlns:o=\"urn:schemas-microsoft-com:office:office\" lang=\"")
                    .append(esc(lang)).append("\"><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\">")
                    .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                    .append("<meta name=\"x-apple-disable-message-reformatting\">")
                    .append("<meta name=\"color-scheme\" content=\"light dark\"><meta name=\"supported-color-schemes\" content=\"light dark\">")
                    .append("<title>").append(esc(title)).append("</title>")
                    .append("<!--[if mso]><noscript><xml><o:OfficeDocumentSettings><o:PixelsPerInch>96</o:PixelsPerInch></o:OfficeDocumentSettings></xml></noscript><![endif]-->")
                    .append("<style>")
                    .append(":root{color-scheme:light dark;supported-color-schemes:light dark;}")
                    .append("body{margin:0!important;padding:0!important;width:100%!important;}")
                    .append("@media only screen and (max-width:600px){")
                    .append(".px{padding-left:24px!important;padding-right:24px!important;}")
                    .append(".outer{padding:0!important;}")
                    .append(".lbl{display:block!important;width:auto!important;padding:16px 0 0!important;}")
                    .append(".val{display:block!important;padding-top:0!important;text-align:left!important;}")
                    .append(".btn-table{width:100%!important;}.btn{display:block!important;text-align:center!important;}")
                    .append("h1{font-size:28px!important;line-height:36px!important;}}")
                    .append("@media (prefers-color-scheme:dark){")
                    .append(".bg-page{background:#15121C!important;}.bg-soft{background:#241E33!important;}")
                    .append(".t-ink{color:#F3F0FA!important;}.t-body{color:#D2CCDD!important;}.t-muted{color:#A49CB2!important;}")
                    .append(".line{border-color:#2E2840!important;}}")
                    .append("[data-ogsc] .t-ink{color:#F3F0FA!important;}[data-ogsc] .t-body{color:#D2CCDD!important;}")
                    .append("[data-ogsc] .t-muted{color:#A49CB2!important;}[data-ogsb] .bg-soft{background:#241E33!important;}")
                    .append("</style></head>")
                    .append("<body class=\"bg-page\" style=\"margin:0;padding:0;background:").append(PAGE)
                    .append(";-webkit-font-smoothing:antialiased;-webkit-text-size-adjust:100%;\">")
                    // Preheader: the grey line inbox lists show after the subject; padded so no body text leaks in.
                    .append("<div style=\"display:none;max-height:0;max-width:0;overflow:hidden;opacity:0;mso-hide:all;font-size:1px;line-height:1px;color:")
                    .append(PAGE).append(";\">").append(esc(preheader))
                    .append("&#8199;&#65279;&#847;".repeat(40)).append("</div>")
                    .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" class=\"bg-page\" style=\"background:")
                    .append(PAGE).append(";\"><tr><td align=\"center\" class=\"outer\" style=\"padding:8px 0 40px;\">")
                    .append("<!--[if mso]><table role=\"presentation\" width=\"600\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr><td><![endif]-->")
                    .append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"max-width:600px;text-align:left;\">")
                    .append(html)
                    .append(footerHtml())
                    .append("</table><!--[if mso]></td></tr></table><![endif]--></td></tr></table></body></html>");
            return out.toString();
        }

        private String footerHtml() {
            if (footer == null) return "";
            String small = "font-family:" + FONT + ";font-size:13px;line-height:20px;color:" + MUTED + ";";
            StringBuilder f = new StringBuilder();
            f.append(row("48px 40px 0", "<div class=\"line\" style=\"" + hair() + "font-size:0;line-height:0;\">&nbsp;</div>"));
            String mark = notBlank(logoUrl)
                    ? "<img src=\"" + esc(logoUrl) + "\" width=\"64\" height=\"27\" alt=\"booqi\" style=\"display:block;width:64px;"
                            + "height:27px;border:0;margin-left:-9px;font-family:" + FONT + ";font-size:16px;font-weight:800;color:" + INK + ";\">"
                    : "<span class=\"t-ink\" style=\"font-family:" + FONT + ";font-size:16px;font-weight:800;color:" + INK + ";\">booqi</span>";
            f.append(row("24px 40px 0", mark));
            StringBuilder lines = new StringBuilder();
            if (notBlank(footer.tagline())) lines.append(esc(footer.tagline())).append("<br><br>");
            if (notBlank(footer.reason())) lines.append(esc(footer.reason())).append("<br>");
            if (notBlank(footer.contactEmail())) {
                lines.append(esc(footer.contactLine())).append(" <a href=\"mailto:").append(esc(footer.contactEmail()))
                        .append("\" class=\"t-muted\" style=\"color:").append(MUTED).append(";text-decoration:underline;\">")
                        .append(esc(footer.contactEmail())).append("</a><br>");
            }
            if (notBlank(footer.unsubscribeUrl())) {
                lines.append("<a href=\"").append(esc(footer.unsubscribeUrl())).append("\" class=\"t-muted\" style=\"color:")
                        .append(MUTED).append(";text-decoration:underline;\">").append(esc(footer.unsubscribeLabel()))
                        .append("</a><br>");
            }
            if (notBlank(footer.legal())) lines.append("<br>").append(esc(footer.legal()));
            f.append(row("8px 40px 0", "<div class=\"t-muted\" style=\"" + small + "\">" + lines + "</div>"));
            return f.toString();
        }
    }
}
