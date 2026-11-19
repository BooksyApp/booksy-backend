package com.booksy.notification.channel;

/**
 * SMS length maths. Text made only of GSM 03.38 characters is sent as GSM-7 (160 per single
 * message, 153 per part of a longer one; an extension character such as { or the euro sign
 * costs two). One character outside it, and Azerbaijani has several (ə ğ ı ş ç), turns the
 * whole message into UCS-2: 70 per single message, 67 per part. A salon must see this before
 * sending, because the same sentence can cost twice as many segments.
 */
public final class MessageText {

    private static final String GSM_BASIC = "@£$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?¡"
            + "ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà";
    private static final String GSM_EXT = "^{}\\[~]|€\f";

    private MessageText() {}

    /** @param encoding GSM7 or UCS2; units = code units used; segments = billable messages (0 for empty text). */
    public record Analysis(String encoding, int length, int units, int segments, int perSegment) {}

    public static Analysis analyse(String text) {
        String t = text == null ? "" : text;
        boolean gsm = true;
        int units = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (GSM_BASIC.indexOf(c) >= 0) units += 1;
            else if (GSM_EXT.indexOf(c) >= 0) units += 2;
            else { gsm = false; break; }
        }
        if (gsm) {
            int segments = units == 0 ? 0 : units <= 160 ? 1 : (int) Math.ceil(units / 153.0);
            return new Analysis("GSM7", t.length(), units, segments, units <= 160 ? 160 : 153);
        }
        int u = t.length();   // UTF-16 code units, which is what UCS-2 messages count
        int segments = u == 0 ? 0 : u <= 70 ? 1 : (int) Math.ceil(u / 67.0);
        return new Analysis("UCS2", t.length(), u, segments, u <= 70 ? 70 : 67);
    }
}
