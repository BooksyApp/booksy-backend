package com.booksy.platform.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import jakarta.mail.internet.MimeMessage;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;

import com.booksy.notification.model.NotificationLog;
import com.booksy.notification.repository.NotificationLogRepository;
import com.booksy.notification.service.NotificationSender;
import com.booksy.notification.service.NotificationSettingsService;

class TestRecipientRouterTest {

    private static final List<String> DEFAULTS =
            TestRecipientRouter.parseEntries("*@staging.getbooqi.tech, *@booqi.test, *@example.com, *+test@*, exact@real.com");

    @Test
    void patternsAndExactEntries() {
        assertThat(TestRecipientRouter.matches("a@staging.getbooqi.tech", DEFAULTS)).isTrue();
        assertThat(TestRecipientRouter.matches("A@Booqi.Test", DEFAULTS)).isTrue();
        assertThat(TestRecipientRouter.matches("x@example.com", DEFAULTS)).isTrue();
        assertThat(TestRecipientRouter.matches("me+test@gmail.com", DEFAULTS)).isTrue();
        assertThat(TestRecipientRouter.matches("EXACT@real.com", DEFAULTS)).isTrue();
        assertThat(TestRecipientRouter.matches("other@real.com", DEFAULTS)).isFalse();
        assertThat(TestRecipientRouter.matches("a@notexample.com.evil.io", DEFAULTS)).isFalse();
        assertThat(TestRecipientRouter.matches("me@gmail.com", DEFAULTS)).isFalse();
        assertThat(TestRecipientRouter.parseEntries("a@b.c\n*@x.y; ,")).containsExactly("a@b.c", "*@x.y");
    }

    @Test
    void flaggedUserIsTestWithoutAnyPattern() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(String.class), any(Object[].class))).thenReturn(List.of(""));
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object[].class))).thenReturn(true);
        assertThat(new TestRecipientRouter(jdbc, "", 1025).isTest("owner@real.com")).isTrue();
    }

    private static <T> Class<T> eq(Class<T> c) { return org.mockito.ArgumentMatchers.eq(c); }

    private NotificationSender sender(TestRecipientRouter router, JavaMailSender real, NotificationLogRepository repo) {
        var settings = mock(NotificationSettingsService.class);
        when(settings.emailIdentityForBooking(any())).thenReturn(Optional.empty());
        var s = new NotificationSender(real, repo, settings, router);
        org.springframework.test.util.ReflectionTestUtils.setField(s, "fromEmail", "noreply@booqi.test");
        return s;
    }

    private NotificationLog row() {
        var l = new NotificationLog();
        l.setType("PLATFORM_BROADCAST");
        l.setStatus("PENDING");
        l.setRecipientEmail("who@x.com");
        l.setSubject("Hi");
        l.setBody("text");
        return l;
    }

    @Test
    void testAccountGoesToSinkNotRealSmtp() {
        JavaMailSender real = mock(JavaMailSender.class);
        JavaMailSender sink = mock(JavaMailSender.class);
        MimeMessage msg = new jakarta.mail.internet.MimeMessage((jakarta.mail.Session) null);
        when(sink.createMimeMessage()).thenReturn(msg);
        var router = mock(TestRecipientRouter.class);
        when(router.isTest("who@x.com")).thenReturn(true);
        when(router.sink()).thenReturn(sink);
        var repo = mock(NotificationLogRepository.class);
        var entry = row();
        when(repo.findById(1L)).thenReturn(Optional.of(entry));
        sender(router, real, repo).deliver(1L);
        verify(sink).send(msg);
        verify(real, never()).send(any(MimeMessage.class));
        assertThat(entry.getRoutedTo()).isEqualTo("test_sink");
        assertThat(entry.getStatus()).isEqualTo("SENT");
    }

    @Test
    void normalAccountGoesToRealSmtp() {
        JavaMailSender real = mock(JavaMailSender.class);
        MimeMessage msg = new jakarta.mail.internet.MimeMessage((jakarta.mail.Session) null);
        when(real.createMimeMessage()).thenReturn(msg);
        var router = mock(TestRecipientRouter.class);
        when(router.isTest(any())).thenReturn(false);
        var repo = mock(NotificationLogRepository.class);
        var entry = row();
        when(repo.findById(1L)).thenReturn(Optional.of(entry));
        sender(router, real, repo).deliver(1L);
        verify(real).send(msg);
        assertThat(entry.getRoutedTo()).isNull();
        assertThat(entry.getStatus()).isEqualTo("SENT");
    }

    @Test
    void missingSinkMeansNotSentAndLogged() {
        JavaMailSender real = mock(JavaMailSender.class);
        var router = mock(TestRecipientRouter.class);
        when(router.isTest("who@x.com")).thenReturn(true);
        when(router.sink()).thenReturn(null);
        var repo = mock(NotificationLogRepository.class);
        var entry = row();
        when(repo.findById(1L)).thenReturn(Optional.of(entry));
        sender(router, real, repo).deliver(1L);
        verify(real, never()).send(any(MimeMessage.class));
        verify(real, never()).createMimeMessage();
        assertThat(entry.getStatus()).isEqualTo("SUPPRESSED");
        assertThat(entry.getRoutedTo()).isEqualTo("test_suppressed");
        verify(repo).save(entry);
    }
}
