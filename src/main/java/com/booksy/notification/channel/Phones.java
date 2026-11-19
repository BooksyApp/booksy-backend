package com.booksy.notification.channel;

/** Phone numbers as the providers want them: international digits only. */
public final class Phones {
    private Phones() {}

    /** Azerbaijani local forms get 994; anything international keeps its code. Null = unusable. */
    public static String digits(String raw) {
        if (raw == null) return null;
        String d = raw.replaceAll("[^0-9]", "");
        if (raw.trim().startsWith("00") && d.length() > 2) d = d.substring(2);
        if (d.length() == 10 && d.startsWith("0")) d = "994" + d.substring(1);
        else if (d.length() == 9 && !d.startsWith("0")) d = "994" + d;
        return d.length() >= 10 && d.length() <= 15 ? d : null;
    }

    /** "***4567": the log and the delivery history of a real provider never hold a whole number. */
    public static String mask(String digits) {
        if (digits == null || digits.length() < 4) return "***";
        return "***" + digits.substring(digits.length() - 4);
    }
}
