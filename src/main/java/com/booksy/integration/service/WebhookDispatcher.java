package com.booksy.integration.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * FG-W5-11: sends the queued webhook deliveries. The database queues them (triggers on appointments
 * and clients), this job sends them: signed, with a timeout, redirects not followed, destination
 * re-checked by {@link OutboundUrlGuard}, and retried with backoff until it succeeds or runs out.
 *
 * Signature: {@code X-Booqi-Signature: sha256=<hex>}, the HMAC-SHA256 of {@code "<timestamp>.<body>"}
 * with the endpoint's secret; the timestamp (epoch seconds) is sent in {@code X-Booqi-Timestamp}.
 */
@Component
public class WebhookDispatcher {

    private static final Logger log = LoggerFactory.getLogger(WebhookDispatcher.class);

    /** Wait before attempt 2, 3, ...; after the last one the delivery is FAILED. */
    static final List<Duration> BACKOFF = List.of(
            Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(30), Duration.ofHours(2), Duration.ofHours(6));
    static final int MAX_ATTEMPTS = BACKOFF.size() + 1;

    private final JdbcTemplate jdbc;
    private final OutboundUrlGuard guard;
    private final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final com.booksy.platform.settings.IntegrationSwitches switches;

    public WebhookDispatcher(JdbcTemplate jdbc, com.booksy.platform.settings.IntegrationSwitches switches) {
        this.jdbc = jdbc;
        this.switches = switches;
        this.guard = new OutboundUrlGuard();
    }

    public static String sign(String secret, long timestamp, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return "sha256=" + HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Due(UUID id, String url, String secret, String event, String payload, int attempts,
                       java.time.OffsetDateTime createdAt) {}

    @Scheduled(fixedDelay = 15_000, initialDelay = 30_000)
    @SchedulerLock(name = "webhookDispatcher", lockAtMostFor = "PT3M", lockAtLeastFor = "PT5S")
    public void dispatchDue() {
        // Ops switched webhooks off: deliveries wait in the queue and go out when it is back on.
        if (!switches.enabled("webhooks")) return;
        List<Due> due = jdbc.query(
                "SELECT d.id, e.url, e.secret, d.event_type, d.payload::text AS payload, d.attempts, d.created_at "
                        + "FROM webhook_deliveries d JOIN webhook_endpoints e ON e.id = d.endpoint_id "
                        + "WHERE d.status = 'PENDING' AND d.next_attempt_at <= NOW() "
                        + "ORDER BY d.next_attempt_at LIMIT 50",
                (rs, n) -> new Due(rs.getObject("id", UUID.class), rs.getString("url"), rs.getString("secret"),
                        rs.getString("event_type"), rs.getString("payload"), rs.getInt("attempts"),
                        rs.getObject("created_at", java.time.OffsetDateTime.class)));
        for (Due d : due) {
            try {
                // Claim it first: if the process dies mid-send, it is retried in two minutes, not lost.
                jdbc.update("UPDATE webhook_deliveries SET next_attempt_at = NOW() + INTERVAL '2 minutes' WHERE id = ?", d.id());
                deliver(d);
            } catch (RuntimeException e) {
                log.warn("webhook delivery {} crashed: {}", d.id(), e.toString());
                finish(d, null, "Internal error");
            }
        }
    }

    /** One tick a day: delivery history older than two weeks goes. */
    @Scheduled(cron = "0 17 3 * * *")
    @SchedulerLock(name = "webhookPurge", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    public void purgeOld() {
        int n = jdbc.update("DELETE FROM webhook_deliveries WHERE created_at < NOW() - INTERVAL '14 days' AND status <> 'PENDING'");
        if (n > 0) log.info("webhook_deliveries: purged {} old rows", n);
    }

    private void deliver(Due d) {
        URI uri;
        try {
            uri = guard.check(d.url());     // again: a name can be re-pointed after it was approved
        } catch (OutboundUrlGuard.Blocked b) {
            jdbc.update("UPDATE webhook_deliveries SET status = 'FAILED', attempts = attempts + 1, "
                    + "last_error = ? WHERE id = ?", "Blocked destination: " + b.getMessage(), d.id());
            return;
        }
        String body = "{\"id\":\"" + d.id() + "\",\"type\":\"" + d.event() + "\",\"createdAt\":\""
                + d.createdAt().toInstant() + "\",\"data\":" + d.payload() + "}";
        long ts = java.time.Instant.now().getEpochSecond();
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("User-Agent", "Booqi-Webhooks/1")
                .header("X-Booqi-Event", d.event())
                .header("X-Booqi-Delivery", d.id().toString())
                .header("X-Booqi-Timestamp", String.valueOf(ts))
                .header("X-Booqi-Signature", sign(d.secret(), ts, body))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try {
            HttpResponse<Void> res = http.send(req, HttpResponse.BodyHandlers.discarding());
            int code = res.statusCode();
            if (code >= 200 && code < 300) {
                jdbc.update("UPDATE webhook_deliveries SET status = 'SUCCESS', attempts = attempts + 1, "
                        + "last_status_code = ?, last_error = NULL, delivered_at = NOW() WHERE id = ?", code, d.id());
            } else {
                finish(d, code, "The receiver answered " + code);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            finish(d, null, "Interrupted");
        } catch (java.io.IOException e) {
            finish(d, null, trim("Could not reach the receiver: " + e.getClass().getSimpleName()));
        }
    }

    /** A failed attempt: schedule the next one, or give up after the last. */
    private void finish(Due d, Integer code, String error) {
        int attempt = d.attempts() + 1;
        if (attempt >= MAX_ATTEMPTS) {
            jdbc.update("UPDATE webhook_deliveries SET status = 'FAILED', attempts = ?, last_status_code = ?, last_error = ? WHERE id = ?",
                    attempt, code, error, d.id());
        } else {
            long seconds = BACKOFF.get(attempt - 1).toSeconds();
            jdbc.update("UPDATE webhook_deliveries SET attempts = ?, last_status_code = ?, last_error = ?, "
                    + "next_attempt_at = NOW() + (? * INTERVAL '1 second') WHERE id = ?",
                    attempt, code, error, seconds, d.id());
        }
    }

    private static String trim(String s) {
        return s.length() > 300 ? s.substring(0, 300) : s;
    }
}
