package com.booksy.notification.email;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.Set;

/**
 * Which language an email goes out in, and dates, durations and money written the way
 * that language writes them.
 *
 * Azerbaijani and Russian month and weekday names are spelled out here rather than taken
 * from the JVM: az locale data is missing or incomplete on many JREs, and Russian needs
 * the genitive month ("17 ноября"), which a plain pattern does not give.
 */
public final class EmailLocale {

    /** Languages with an email translation (messages_<lang>.properties). */
    public static final Set<String> SUPPORTED = Set.of("az", "ru", "en", "es");

    private static final String[] AZ_MONTHS = {"yanvar", "fevral", "mart", "aprel", "may", "iyun", "iyul",
        "avqust", "sentyabr", "oktyabr", "noyabr", "dekabr"};
    private static final String[] AZ_DAYS = {"bazar ertəsi", "çərşənbə axşamı", "çərşənbə", "cümə axşamı",
        "cümə", "şənbə", "bazar"};
    private static final String[] RU_MONTHS = {"января", "февраля", "марта", "апреля", "мая", "июня", "июля",
        "августа", "сентября", "октября", "ноября", "декабря"};
    private static final String[] RU_DAYS = {"понедельник", "вторник", "среда", "четверг", "пятница", "суббота",
        "воскресенье"};

    private EmailLocale() {}

    /** The base language of a tag ("az-AZ" -> "az") when we ship it; else null. */
    public static String supported(String tag) {
        if (tag == null || tag.isBlank()) return null;
        String base = tag.trim().toLowerCase(Locale.ROOT).split("[-_]")[0];
        return SUPPORTED.contains(base) ? base : null;
    }

    /**
     * The recipient's own saved language first; then the language the booking was made in
     * (stored empty when unknown); then the salon country's default; then English.
     */
    public static String resolve(String userLocale, String bookingLocale, String countryLocale) {
        String user = supported(userLocale);
        if (user != null) return user;
        String booking = supported(bookingLocale);
        if (booking != null) return booking;
        String country = supported(countryLocale);
        return country != null ? country : "en";
    }

    /** "17 noyabr 2026, çərşənbə axşamı" · "вторник, 17 ноября 2026" · "Tuesday, 17 November 2026". */
    public static String longDate(LocalDate d, String lang) {
        if (d == null) return "";
        int m = d.getMonthValue() - 1;
        int w = d.getDayOfWeek().getValue() - 1;
        return switch (lang) {
            case "az" -> d.getDayOfMonth() + " " + AZ_MONTHS[m] + " " + d.getYear() + ", " + AZ_DAYS[w];
            case "ru" -> RU_DAYS[w] + ", " + d.getDayOfMonth() + " " + RU_MONTHS[m] + " " + d.getYear();
            case "es" -> d.format(DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM 'de' yyyy", Locale.forLanguageTag("es")));
            default -> d.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.ENGLISH));
        };
    }

    /** Short form for subject lines: "17 noyabr" · "17 ноября" · "Tue 17 Nov". */
    public static String shortDate(LocalDate d, String lang) {
        if (d == null) return "";
        int m = d.getMonthValue() - 1;
        return switch (lang) {
            case "az" -> d.getDayOfMonth() + " " + AZ_MONTHS[m];
            case "ru" -> d.getDayOfMonth() + " " + RU_MONTHS[m];
            case "es" -> d.format(DateTimeFormatter.ofPattern("d MMM", Locale.forLanguageTag("es")));
            default -> d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + " "
                    + d.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH));
        };
    }

    /** Accepts "2026-11-17"; anything unparseable comes back as null. */
    public static LocalDate parseDate(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return LocalDate.parse(s.trim().length() > 10 ? s.trim().substring(0, 10) : s.trim());
        } catch (Exception e) {
            return null;
        }
    }

    public static LocalTime parseTime(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            String t = s.trim();
            return LocalTime.parse(t.length() == 4 ? "0" + t : t.length() > 8 ? t.substring(0, 8) : t);
        } catch (Exception e) {
            return null;
        }
    }

    public static String time(LocalTime t) {
        return t == null ? "" : t.format(DateTimeFormatter.ofPattern("HH:mm"));
    }

    /** "1 saat 30 dəq" · "1 ч 30 мин" · "1 h 30 min"; empty for zero or unknown. */
    public static String duration(long minutes, String lang) {
        if (minutes <= 0) return "";
        long h = minutes / 60;
        long m = minutes % 60;
        String hu = switch (lang) {
            case "az" -> " saat";
            case "ru" -> " ч";
            default -> " h";
        };
        String mu = switch (lang) {
            case "az" -> " dəq";
            case "ru" -> " мин";
            default -> " min";
        };
        if (h == 0) return m + mu;
        return m == 0 ? h + hu : h + hu + " " + m + mu;
    }

    /** "45 ₼" · "45,50 zł" · "45.50 USD": the currency's sign where it has a common one. */
    public static String money(BigDecimal amount, String currency, String lang) {
        if (amount == null) return "";
        String code = currency == null || currency.isBlank() ? "" : currency.trim().toUpperCase(Locale.ROOT);
        BigDecimal v = amount.setScale(2, RoundingMode.HALF_UP);
        String num = v.stripTrailingZeros().scale() <= 0 ? v.setScale(0, RoundingMode.UNNECESSARY).toPlainString()
                : v.toPlainString();
        if (!"en".equals(lang)) num = num.replace('.', ',');
        String sign = switch (code) {
            case "AZN" -> "₼";
            case "PLN" -> "zł";
            case "EUR" -> "€";
            case "RUB" -> "₽";
            default -> code;
        };
        return sign.isEmpty() ? num : num + " " + sign;
    }

    /** Sentence-case the first letter (a weekday that opens a line). */
    public static String capitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
    }

    private static final String[] RU_DAYS_ACC = {"в понедельник", "во вторник", "в среду", "в четверг", "в пятницу",
        "в субботу", "в воскресенье"};

    /**
     * How a person says the day relative to today: "bu gün" / "sabah" / "cümə" / "17 noyabr";
     * "сегодня" / "завтра" / "в пятницу" / "17 ноября"; "today" / "tomorrow" / "on Friday" / "on 17 November".
     */
    public static String dayPhrase(LocalDate d, LocalDate today, String lang) {
        if (d == null) return "";
        long ahead = today == null ? 99 : java.time.temporal.ChronoUnit.DAYS.between(today, d);
        int w = d.getDayOfWeek().getValue() - 1;
        int m = d.getMonthValue() - 1;
        return switch (lang) {
            case "az" -> ahead == 0 ? "bu gün" : ahead == 1 ? "sabah"
                    : ahead > 1 && ahead < 7 ? AZ_DAYS[w] : d.getDayOfMonth() + " " + AZ_MONTHS[m];
            case "ru" -> ahead == 0 ? "сегодня" : ahead == 1 ? "завтра"
                    : ahead > 1 && ahead < 7 ? RU_DAYS_ACC[w] : d.getDayOfMonth() + " " + RU_MONTHS[m];
            default -> ahead == 0 ? "today" : ahead == 1 ? "tomorrow"
                    : ahead > 1 && ahead < 7 ? "on " + d.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH)
                    : "on " + d.getDayOfMonth() + " " + d.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH);
        };
    }

    private static final String[] AZ_ONES = {"", "bir", "iki", "üç", "dörd", "beş", "altı", "yeddi", "səkkiz", "doqquz"};
    private static final String[] AZ_TENS = {"", "on", "iyirmi", "otuz", "qırx", "əlli"};

    /**
     * "14:30-da", "11:00-də": the locative suffix follows the last spoken word of the time
     * (14:30 is "on dörd otuz" so -da; 11:00 is "on bir" so -də) by vowel harmony.
     */
    public static String azAt(LocalTime t) {
        if (t == null) return "";
        int n = t.getMinute() != 0 ? t.getMinute() : t.getHour();
        String word = n == 0 ? "sıfır" : n % 10 != 0 ? AZ_ONES[n % 10] : AZ_TENS[n / 10];
        char last = 'a';
        for (char c : word.toCharArray()) if ("aıoueəiöü".indexOf(c) >= 0) last = c;
        return time(t) + ("aıou".indexOf(last) >= 0 ? "-da" : "-də");
    }
}
