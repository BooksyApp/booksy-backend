package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import com.booksy.notification.api.WaitlistNotification;
import com.booksy.notification.dto.BookingNotificationEvent;
import com.booksy.notification.email.EmailLocale;

/**
 * Renders every email in az, ru and en with realistic data and checks each one is complete
 * (no raw {0}, no missing key, right language). The HTML is written out for review in a
 * browser: to target/email-previews, or to -Dbooqi.email.previews=<dir>.
 */
class EmailPreviewTest {

    private static final String[] LANGS = {"az", "ru", "en"};

    /** Answers the two queries the template service makes, with one Baku salon and a two-service visit. */
    static final class FakeJdbc extends JdbcTemplate {
        String userLocale;
        boolean cancelledItem;
        String secondMaster;

        @Override
        public List<Map<String, Object>> queryForList(String sql, Object... args) {
            if (sql.contains("FROM waitlist_entries")) {
                return List.of(row("id", 9L, "color", "#0f766e", "address", "Nizami küçəsi 10, Bakı",
                        "default_locale", "az", "user_locale", userLocale));
            }
            if (sql.contains("WHERE a.visit_id")) {
                List<Map<String, Object>> out = new ArrayList<>();
                out.add(row("service_name", "Saç kəsimi", "start_time", LocalTime.of(10, 0), "end_time", LocalTime.of(10, 45),
                        "price", new BigDecimal("25.00"), "status", "CONFIRMED", "staff_name", "Nigar"));
                if (cancelledItem) {
                    out.add(row("service_name", "Manikür", "start_time", LocalTime.of(10, 45), "end_time", LocalTime.of(11, 30),
                            "price", new BigDecimal("20.00"), "status", "CANCELLED", "staff_name", "Leyla"));
                }
                out.add(row("service_name", "Saç boyama", "start_time", LocalTime.of(11, 30), "end_time", LocalTime.of(12, 30),
                        "price", new BigDecimal("60.50"), "status", "CONFIRMED",
                        "staff_name", secondMaster != null ? secondMaster : "Nigar"));
                return out;
            }
            if (sql.contains("FROM appointments a JOIN businesses")) {
                return List.of(row("public_id", "7f1c2a9e-1111-4c4c-9a9a-0c0ffee00001", "visit_id", "v-1",
                        "client_answers", "[{\"question\":\"Allergiyanız var?\",\"answer\":\"Lateks\"}]",
                        "preferred_locale", "en", "payment_preference", "SALON", "business_id", 9L, "currency", "AZN",
                        "business_name", "Bakı Studio", "address", "Nizami küçəsi 10, Səbail, Bakı",
                        "latitude", 40.3777, "longitude", 49.8531, "timezone", "Asia/Baku", "brand_color", "#0f766e",
                        "country_locale", "az", "staff_name", "Nigar", "user_locale", userLocale,
                        "cover_image_url", System.getProperty("booqi.email.cover")));
            }
            return List.of();
        }

        @Override
        public <T> List<T> queryForList(String sql, Class<T> type, Object... args) {
            if (sql.contains("preferred_locale FROM users")) return List.of(type.cast(userLocale));
            if (sql.contains("default_locale")) return List.of(type.cast("az"));
            if (sql.contains("brand_color")) return List.of(type.cast("#0f766e"));
            if (sql.contains("SELECT role")) return List.of(type.cast("CUSTOMER"));
            return List.of();
        }

        private static Map<String, Object> row(Object... kv) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
            return m;
        }
    }

    private static EmailTemplateService service(FakeJdbc jdbc) {
        ResourceBundleMessageSource ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        ms.setFallbackToSystemLocale(false);
        EmailTemplateService s = new EmailTemplateService(ms);
        s.setJdbc(jdbc);
        ReflectionTestUtils.setField(s, "siteUrl", "http://localhost:3000");
        ReflectionTestUtils.setField(s, "apiPublicUrl", "http://localhost:8090");
        return s;
    }

    private static BookingNotificationEvent event(String type, String note) {
        String date = LocalDate.now(java.time.ZoneId.of("Asia/Baku")).plusDays(1).toString();
        return new BookingNotificationEvent(1L, type, "aysel@example.test", "Aysel Məmmədova", null,
                "Saç kəsimi", "Nigar", "Bakı Studio", date, "10:00", "10:45", new BigDecimal("25.00"), "en", note,
                "BOOKING_VISIT_CHANGED".equals(type) ? "Manikür" : null,
                "BOOKING_VISIT_CHANGED".equals(type) ? "Saç kəsimi + Saç boyama" : null,
                "BOOKING_VISIT_CHANGED".equals(type) ? "10:00" : null,
                "BOOKING_VISIT_CHANGED".equals(type) ? "12:30" : null,
                "BOOKING_VISIT_CHANGED".equals(type) ? new BigDecimal("85.50") : null);
    }

    private static void write(String name, String html) throws Exception {
        Path dir = Path.of(System.getProperty("booqi.email.previews", "target/email-previews"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name + ".html"), html, StandardCharsets.UTF_8);
    }

    private static void assertComplete(String html, String text) {
        assertThat(html).doesNotContain("{0}").doesNotContain("{1}").doesNotContain("{2}").doesNotContain("null")
                .contains("brand/email-logo.png").contains("support@getbooqi.tech").doesNotContain("Tone");
        assertThat(text).doesNotContain("{0}").doesNotContain("{1}");
    }

    /** m-17: a two-master visit names both masters, and the plain-text date is human, not ISO. */
    @Test
    void confirmedTextListsEveryMasterAndUsesAHumanDate() {
        FakeJdbc jdbc = new FakeJdbc();
        jdbc.userLocale = "az";
        jdbc.secondMaster = "Leyla";
        EmailTemplateService s = service(jdbc);
        BookingNotificationEvent e = new BookingNotificationEvent(1L, "BOOKING_CONFIRMED", "aysel@example.test",
                "Aysel", null, "Saç kəsimi + Saç boyama", "Nigar", "Bakı Studio", "2026-11-30", "10:00", "12:30",
                new BigDecimal("85.50"), "az", null, null, null, null, null, null, null);
        String body = s.bookingConfirmedBody(e);
        assertThat(body).contains("Usta: Nigar · Leyla").contains("Tarix: 30 noyabr").doesNotContain("2026-11-30");

        // one master (same name on both parts) stays a single name
        jdbc.secondMaster = null;
        assertThat(service(jdbc).bookingConfirmedBody(e)).contains("Usta: Nigar\n");
    }

    @Test
    void everyEmailRendersInEveryLanguage() throws Exception {
        Map<String, String[]> booking = new LinkedHashMap<>();
        booking.put("booking-confirmed", new String[] {"BOOKING_CONFIRMED",
            "Gəlməzdən 10 dəqiqə əvvəl olun. Saçınızı yuyub gəlməyin."});
        booking.put("booking-reminder", new String[] {"BOOKING_REMINDER", null});
        booking.put("booking-cancelled", new String[] {"BOOKING_CANCELLED", "Usta xəstələndi, üzr istəyirik."});
        booking.put("booking-visit-changed", new String[] {"BOOKING_VISIT_CHANGED", "Leyla bu gün işdə deyil."});
        booking.put("booking-updated", new String[] {"BOOKING_UPDATED", null});
        booking.put("booking-rescheduled", new String[] {"BOOKING_RESCHEDULED", null});
        booking.put("review-request", new String[] {"REVIEW_REQUEST", null});
        booking.put("payment-failed", new String[] {"PAYMENT_FAILED", null});

        for (String lang : LANGS) {
            for (var b : booking.entrySet()) {
                FakeJdbc jdbc = new FakeJdbc();
                jdbc.userLocale = lang;
                jdbc.cancelledItem = "BOOKING_VISIT_CHANGED".equals(b.getValue()[0]);
                EmailTemplateService s = service(jdbc);
                BookingNotificationEvent e = event(b.getValue()[0], b.getValue()[1]);
                String subject = switch (e.eventType()) {
                    case "BOOKING_CONFIRMED" -> s.bookingConfirmedSubject(e);
                    case "BOOKING_REMINDER" -> s.bookingReminderSubject(e);
                    case "BOOKING_CANCELLED" -> s.bookingCancelledSubject(e);
                    case "BOOKING_VISIT_CHANGED" -> s.visitChangedSubject(e);
                    case "BOOKING_RESCHEDULED" -> s.bookingRescheduledSubject(e);
                    case "REVIEW_REQUEST" -> s.reviewRequestSubject(e);
                    case "PAYMENT_FAILED" -> s.paymentFailedSubject(e);
                    default -> s.bookingUpdatedSubject(e);
                };
                EmailTemplateService.Rendered r = s.renderBooking(e, subject, "text");
                assertComplete(r.html(), subject);
                assertThat(r.html()).contains("lang=\"" + lang + "\"");
                write(b.getKey() + "-" + lang, r.html());
            }

            FakeJdbc jdbc = new FakeJdbc();
            jdbc.userLocale = lang;
            EmailTemplateService s = service(jdbc);
            EmailTemplateService.Rendered w = s.renderWaitlist(new WaitlistNotification(5L, "aysel@example.test",
                    "Aysel", null, "Saç boyama", "Bakı Studio", LocalDate.now().plusDays(3), "en"));
            assertComplete(w.html(), w.text());
            write("waitlist-available-" + lang, w.html());

            EmailTemplateService.Rendered reset = s.renderPasswordReset("aysel@example.test",
                    "http://localhost:3000/reset-password?token=preview", 60);
            assertComplete(reset.html(), reset.text());
            write("password-reset-" + lang, reset.html());

            EmailTemplateService.Rendered invite = s.renderStaffInvite("nigar@example.test", "Nigar Əliyeva",
                    "Bakı Studio", 9L, "http://localhost:5173/manage/accept-invite?token=preview", 7);
            assertComplete(invite.html(), invite.text());
            write("staff-invite-" + lang, invite.html());

            EmailTemplateService.Rendered campaign = s.renderSalonCampaign("aysel@example.test", 9L, "Bakı Studio",
                    "Noyabrda manikürə 20% endirim",
                    "Salam! Bu ay bütün manikür xidmətlərinə 20% endirim edirik.\n\nTəklif 30 noyabradək keçərlidir.");
            assertComplete(campaign.html(), campaign.text());
            assertThat(campaign.html()).contains("/profile");
            write("marketing-campaign-" + lang, campaign.html());

            // Support module texts (SupportMailer) through the same layout, footer in the recipient's language.
            ResourceBundleMessageSource ms = new ResourceBundleMessageSource();
            ms.setBasename("messages");
            ms.setDefaultEncoding("UTF-8");
            ms.setFallbackToSystemLocale(false);
            java.util.Locale loc = java.util.Locale.forLanguageTag(lang);
            Object[][] support = {
                {"created", new Object[] {"BQ-1042", "Rezerv görünmür", "Salam, dünən rezerv etdim, amma siyahıda yoxdur.", ""}},
                {"reply", new Object[] {"BQ-1042", "Rezerv görünmür", "Rezervin yerindədir — tətbiqi yenilə, görünəcək.",
                    "http://localhost:3000/support/BQ-1042?key=preview"}},
                {"resolved", new Object[] {"BQ-1042", "Rezerv görünmür", ""}}};
            for (Object[] sp : support) {
                String key = "support." + sp[0];
                EmailTemplateService.Rendered r = s.renderPlain("aysel@example.test",
                        ms.getMessage(key + ".subject", (Object[]) sp[1], loc),
                        ms.getMessage(key + ".body", (Object[]) sp[1], loc).strip());
                assertComplete(r.html(), r.text());
                write("support-" + sp[0] + "-" + lang, r.html());
            }
        }

        write("platform-broadcast-en", EmailTemplate.html("booqi is now live in Baku",
                "Hi,\n\nWe have news for every salon on booqi.\n\nhttp://localhost:3000/for-business", "http://localhost:3000"));
    }

    @Test
    void azerbaijaniDatesAreSpelledOutWithoutJvmLocaleData() {
        LocalDate d = LocalDate.of(2026, 11, 17);
        assertThat(EmailLocale.longDate(d, "az")).isEqualTo("17 noyabr 2026, çərşənbə axşamı");
        assertThat(EmailLocale.longDate(d, "ru")).isEqualTo("вторник, 17 ноября 2026");
        assertThat(EmailLocale.longDate(d, "en")).isEqualTo("Tuesday, 17 November 2026");
        assertThat(EmailLocale.duration(90, "az")).isEqualTo("1 saat 30 dəq");
        assertThat(EmailLocale.money(new BigDecimal("85.50"), "AZN", "az")).isEqualTo("85,50 ₼");
        assertThat(EmailLocale.azAt(LocalTime.of(14, 30))).isEqualTo("14:30-da");
        assertThat(EmailLocale.azAt(LocalTime.of(11, 0))).isEqualTo("11:00-də");
        assertThat(EmailLocale.azAt(LocalTime.of(10, 0))).isEqualTo("10:00-da");
        assertThat(EmailLocale.azAt(LocalTime.of(9, 45))).isEqualTo("09:45-də");
        assertThat(EmailLocale.dayPhrase(d.plusDays(1), d, "az")).isEqualTo("sabah");
        assertThat(EmailLocale.dayPhrase(d.plusDays(3), d, "ru")).isEqualTo("в пятницу");
    }

    @Test
    void languageComesFromTheRecipientThenBookingThenCountry() {
        assertThat(EmailLocale.resolve("ru", "en", "az")).isEqualTo("ru");
        assertThat(EmailLocale.resolve(null, "en", "az")).isEqualTo("en");
        assertThat(EmailLocale.resolve(null, "", "az")).isEqualTo("az");
        assertThat(EmailLocale.resolve(null, "es", "az")).isEqualTo("es");
        assertThat(EmailLocale.resolve(null, null, "pl")).isEqualTo("en");
    }
}
