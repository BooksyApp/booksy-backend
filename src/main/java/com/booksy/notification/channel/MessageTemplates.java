package com.booksy.notification.channel;

import java.util.List;

/**
 * The texts of the reminder, in the client's language. One definition feeds the SMS, the WhatsApp
 * template (its body, with {{1}}..{{6}} for the parameters, is what is submitted to Meta for
 * approval) and the preview in the hub.
 *
 * Parameters, in order: 1 first name, 2 salon, 3 service, 4 date, 5 time, 6 manage link.
 */
public final class MessageTemplates {

    public static final String REMINDER = "booking_reminder";

    private MessageTemplates() {}

    public static String lang(String raw) {
        if (raw == null) return "az";
        String l = raw.trim().toLowerCase();
        return l.startsWith("ru") ? "ru" : l.startsWith("en") ? "en" : "az";
    }

    /** The approved-template body with numbered placeholders. */
    public static String whatsappBody(String lang) {
        return switch (lang(lang)) {
            case "ru" -> "Здравствуйте, {{1}}! Напоминаем: {{4}} в {{5}} — {{3}}, {{2}}. Отменить или перенести: {{6}}";
            case "en" -> "Hi {{1}}! A reminder: {{4}} at {{5}} — {{3}} at {{2}}. To cancel or reschedule: {{6}}";
            default -> "Salam {{1}}! Xatırlatma: {{4}} saat {{5}} — {{2}}, {{3}}. Ləğv etmək və ya dəyişmək üçün: {{6}}";
        };
    }

    /** The body with the parameters filled in (preview, and the text the test sink records). */
    public static String render(String lang, List<String> params) {
        String out = whatsappBody(lang);
        for (int i = params.size(); i >= 1; i--) {
            out = out.replace("{{" + i + "}}", params.get(i - 1) == null ? "" : params.get(i - 1));
        }
        return out;
    }

    /** SMS: the same words. Kept short because every 67/153 characters is a billed segment. */
    public static String sms(String lang, List<String> params) {
        return render(lang, params);
    }

    public static List<String> sampleParams(String lang) {
        return switch (lang(lang)) {
            case "ru" -> List.of("Анна", "Салон Роза", "Стрижка", "завтра", "14:30", "https://getbooqi.tech/activity/…");
            case "en" -> List.of("Anna", "Rose Salon", "Haircut", "tomorrow", "14:30", "https://getbooqi.tech/activity/…");
            default -> List.of("Aysel", "Rose Salon", "Saç kəsimi", "sabah", "14:30", "https://getbooqi.tech/activity/…");
        };
    }
}
