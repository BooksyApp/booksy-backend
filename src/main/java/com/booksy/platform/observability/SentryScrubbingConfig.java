package com.booksy.platform.observability;

import java.util.regex.Pattern;

import io.sentry.Sentry;
import io.sentry.SentryEvent;
import io.sentry.SentryOptions;
import io.sentry.protocol.Message;
import io.sentry.protocol.Request;
import io.sentry.protocol.SentryException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;

/**
 * PII scrubbing for error events sent to Better Stack Errors (Sentry SDK).
 *
 * <p>{@code send-default-pii=false} already drops cookies, auth headers, IPs and user data; this
 * callback additionally masks e-mail addresses, phone numbers and bearer/JWT tokens that may sit
 * in exception or log messages, and drops request bodies and query strings. The SDK is inert when
 * {@code SENTRY_DSN} is empty, so none of this runs locally or in production until configured.
 */
@Configuration
public class SentryScrubbingConfig {

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE = Pattern.compile("\\+\\d[\\d \\-]{7,16}\\d|\\b(?:994|0)\\d{9}\\b");
    private static final Pattern BEARER = Pattern.compile("(?i)bearer\\s+[A-Za-z0-9._\\-]+");
    private static final Pattern JWT = Pattern.compile("eyJ[A-Za-z0-9_\\-]+\\.[A-Za-z0-9_\\-]+\\.[A-Za-z0-9_\\-]+");

    static String scrub(String s) {
        if (s == null) {
            return null;
        }
        String out = EMAIL.matcher(s).replaceAll("[email]");
        out = JWT.matcher(out).replaceAll("[jwt]");
        out = BEARER.matcher(out).replaceAll("Bearer [token]");
        return PHONE.matcher(out).replaceAll("[phone]");
    }

    @Bean
    public SentryOptions.BeforeSendCallback sentryScrubbingBeforeSend() {
        return (SentryEvent event, io.sentry.Hint hint) -> {
            Message message = event.getMessage();
            if (message != null) {
                message.setMessage(scrub(message.getMessage()));
                message.setFormatted(scrub(message.getFormatted()));
                message.setParams(null);
            }
            if (event.getExceptions() != null) {
                for (SentryException ex : event.getExceptions()) {
                    ex.setValue(scrub(ex.getValue()));
                }
            }
            Request request = event.getRequest();
            if (request != null) {
                request.setData(null);
                request.setQueryString(null);
                request.setCookies(null);
            }
            event.setUser(null);
            return event;
        };
    }

    /**
     * One-off pipeline check, OFF by default: with {@code SENTRY_TEST_EVENT_ON_STARTUP=true} the app
     * sends a single test error after start-up. No HTTP route, so nothing is exposed.
     */
    @Value("${SENTRY_TEST_EVENT_ON_STARTUP:false}")
    private boolean testEventOnStartup;

    @EventListener(ApplicationReadyEvent.class)
    public void sendTestEventIfRequested() {
        if (testEventOnStartup && Sentry.isEnabled()) {
            Sentry.captureException(new IllegalStateException("booqi Sentry pipeline test event (startup)"));
        }
    }
}
