package com.booksy.notification.email;

/**
 * The text, HTML and optional calendar file of one email, kept in the single
 * {@code notification_log.body} column.
 *
 * The HTML is rendered when the notification is created (that is when the booking, the
 * salon and the recipient's language are known) but sent later, possibly by the retry job.
 * Packing it behind markers keeps the table as it is: no migration while other work is
 * adding migrations. A body without the markers is an older row or a plain broadcast and
 * is laid out from its text, as before.
 */
public record EmailEnvelope(String text, String html, String ics) {

    static final String HTML_MARK = "\n\n<!--booqi:html-->\n";
    static final String ICS_MARK = "\n<!--booqi:ics-->\n";

    public static String pack(String text, String html, String ics) {
        StringBuilder b = new StringBuilder(text == null ? "" : text);
        if (html != null && !html.isBlank()) {
            b.append(HTML_MARK).append(html);
            if (ics != null && !ics.isBlank()) b.append(ICS_MARK).append(ics);
        }
        return b.toString();
    }

    public static EmailEnvelope unpack(String body) {
        if (body == null) return new EmailEnvelope("", null, null);
        int h = body.indexOf(HTML_MARK);
        if (h < 0) return new EmailEnvelope(body, null, null);
        String text = body.substring(0, h);
        String rest = body.substring(h + HTML_MARK.length());
        int i = rest.indexOf(ICS_MARK);
        return i < 0 ? new EmailEnvelope(text, rest, null)
                : new EmailEnvelope(text, rest.substring(0, i), rest.substring(i + ICS_MARK.length()));
    }

    /** Just the readable text (for anything that shows a log row to a person). */
    public static String textOf(String body) {
        return unpack(body).text();
    }
}
