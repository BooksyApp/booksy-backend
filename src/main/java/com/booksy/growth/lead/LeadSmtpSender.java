package com.booksy.growth.lead;

import java.nio.charset.StandardCharsets;
import java.util.Properties;

import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/**
 * Dedicated SMTP sender (Hostinger mailbox by default) for the salon-lead emails only. It is deliberately NOT a
 * Spring bean of type JavaMailSender: every other email keeps using the guarded notification pipeline.
 * Disabled or without credentials it reports "not ready" and callers skip with a warning.
 */
@Component
@Slf4j
public class LeadSmtpSender {

    private final boolean enabled;
    private final String username;
    private final String fromAddress;
    private final String fromName;
    private final JavaMailSenderImpl sender;

    public LeadSmtpSender(@Value("${booqi.leads.smtp.enabled:false}") boolean enabled,
                          @Value("${booqi.leads.smtp.host:smtp.hostinger.com}") String host,
                          @Value("${booqi.leads.smtp.port:465}") int port,
                          @Value("${booqi.leads.smtp.username:}") String username,
                          @Value("${booqi.leads.smtp.password:}") String password,
                          @Value("${booqi.leads.smtp.ssl:true}") boolean ssl,
                          @Value("${booqi.leads.smtp.from-address:support@getbooqi.tech}") String fromAddress,
                          @Value("${booqi.leads.smtp.from-name:booqi}") String fromName) {
        this.enabled = enabled;
        this.username = username == null ? "" : username.trim();
        this.fromAddress = fromAddress == null || fromAddress.isBlank() ? this.username : fromAddress.trim();
        this.fromName = fromName == null || fromName.isBlank() ? "booqi" : fromName.trim();
        JavaMailSenderImpl s = new JavaMailSenderImpl();
        s.setHost(host);
        s.setPort(port);
        s.setUsername(this.username);
        s.setPassword(password == null ? "" : password);
        s.setDefaultEncoding(StandardCharsets.UTF_8.name());
        Properties p = s.getJavaMailProperties();
        p.put("mail.smtp.auth", "true");
        // Implicit SSL (port 465) or STARTTLS (587). The JVM trust store verifies the server: no trust-all.
        p.put("mail.smtp.ssl.enable", String.valueOf(ssl));
        p.put("mail.smtp.starttls.enable", String.valueOf(!ssl));
        p.put("mail.smtp.ssl.checkserveridentity", "true");
        p.put("mail.smtp.connectiontimeout", "5000");
        p.put("mail.smtp.timeout", "10000");
        p.put("mail.smtp.writetimeout", "10000");
        this.sender = s;
        this.ready = enabled && !this.username.isBlank() && password != null && !password.isBlank()
                && !this.fromAddress.isBlank();
    }

    private final boolean ready;

    public boolean ready() {
        return ready;
    }

    public boolean enabled() {
        return enabled;
    }

    /** Sends one message (text + simple HTML). Throws on failure; callers log and swallow. */
    public void send(String to, String subject, String body, String replyTo) throws Exception {
        send(to, subject, body, html(body), replyTo);
    }

    /** Multipart/alternative: a plain-text part plus an HTML part. */
    public void send(String to, String subject, String text, String htmlBody, String replyTo) throws Exception {
        MimeMessage msg = sender.createMimeMessage();
        MimeMessageHelper h = new MimeMessageHelper(msg, true, StandardCharsets.UTF_8.name());
        h.setFrom(new InternetAddress(fromAddress, fromName, StandardCharsets.UTF_8.name()));
        h.setTo(to);
        if (replyTo != null && !replyTo.isBlank()) h.setReplyTo(replyTo.trim());
        h.setSubject(subject.replaceAll("[\\r\\n]+", " "));
        h.setText(text, htmlBody);
        sender.send(msg);
    }

    static String html(String body) {
        String esc = HtmlUtils.htmlEscape(body).replace("\n", "<br>");
        return "<div style=\"font-family:Arial,Helvetica,sans-serif;font-size:15px;line-height:1.6;color:#1b1b1f;"
                + "max-width:560px;margin:0 auto;padding:24px\"><div style=\"font-size:22px;font-weight:800;"
                + "letter-spacing:-0.04em;margin-bottom:16px\">booqi</div>" + esc + "</div>";
    }
}
