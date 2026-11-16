package com.booksy.platform.mail;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

/**
 * Decides whether an email is for a test account and, if so, where it goes instead of the
 * real SMTP provider: a separate sink (Mailpit), configured with MAIL_TEST_SINK_HOST/PORT.
 * With no sink configured test mail is not sent at all (fail-safe: it never reaches the
 * real provider).
 *
 * A test account is any of: users.is_test, an owner or staff member of a businesses.is_test
 * salon, an address matching a pattern or listed exactly in platform_settings
 * 'mail.test_recipients' (comma/space/newline separated; '*' is a wildcard).
 */
@Component
public class TestRecipientRouter {

    private static final Logger log = LoggerFactory.getLogger(TestRecipientRouter.class);
    public static final String SETTING_KEY = "mail.test_recipients";

    private final JdbcTemplate jdbc;
    private final JavaMailSenderImpl sink;

    public TestRecipientRouter(JdbcTemplate jdbc,
                               @Value("${mail.test-sink.host:}") String sinkHost,
                               @Value("${mail.test-sink.port:1025}") int sinkPort) {
        this.jdbc = jdbc;
        if (sinkHost == null || sinkHost.isBlank()) {
            this.sink = null;
        } else {
            this.sink = new JavaMailSenderImpl();
            this.sink.setHost(sinkHost.trim());
            this.sink.setPort(sinkPort);
            this.sink.setDefaultEncoding("UTF-8");
        }
    }

    /** The sink sender, or null when none is configured (test mail must then be dropped). */
    public JavaMailSender sink() {
        return sink;
    }

    public boolean isTest(String email) {
        if (email == null || email.isBlank()) return false;
        try {
            String setting = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?",
                    String.class, SETTING_KEY).stream().findFirst().orElse("");
            if (matches(email, parseEntries(setting))) return true;
            Boolean flagged = jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM users u WHERE LOWER(u.email) = LOWER(?) AND (u.is_test "
                    + "OR EXISTS (SELECT 1 FROM businesses b WHERE b.is_test AND (b.owner_id = u.id OR b.id = u.business_id))))",
                    Boolean.class, email.trim());
            return Boolean.TRUE.equals(flagged);
        } catch (Exception e) {
            log.warn("Could not check test-account status of {}: {}", com.booksy.platform.LogMask.email(email), e.toString());
            return false;
        }
    }

    public static List<String> parseEntries(String setting) {
        if (setting == null) return List.of();
        return Arrays.stream(setting.split("[\\s,;]+")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    /** Case-insensitive; an entry with '*' is a pattern, anything else must match exactly. */
    public static boolean matches(String email, List<String> entries) {
        String e = email.trim().toLowerCase(Locale.ROOT);
        for (String entry : entries) {
            String p = entry.toLowerCase(Locale.ROOT);
            if (!p.contains("*")) {
                if (p.equals(e)) return true;
                continue;
            }
            String regex = Arrays.stream(p.split("\\*", -1)).map(Pattern::quote)
                    .reduce((a, b) -> a + ".*" + b).orElse("");
            if (e.matches(regex)) return true;
        }
        return false;
    }
}
