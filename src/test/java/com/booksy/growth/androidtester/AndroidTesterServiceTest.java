package com.booksy.growth.androidtester;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.notification.api.PlatformMessageApi;

class AndroidTesterServiceTest {

    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    PlatformMessageApi messages = mock(PlatformMessageApi.class);
    AndroidTesterService service = new AndroidTesterService(jdbc, messages);

    void settings(String optin, String store) {
        when(jdbc.queryForList(anyString(), eq(String.class), eq("app.android_optin_url"))).thenReturn(List.of(optin));
        when(jdbc.queryForList(anyString(), eq(String.class), eq("app.android_url"))).thenReturn(List.of(store));
    }

    void existing(String status, boolean due) {
        when(jdbc.queryForList(contains("lower(email)"), eq("a@b.az"), eq("BUSINESS")))
                .thenReturn(List.of(Map.of("id", 7L, "status", status, "name", "Aysel", "due", due)));
    }

    @Test
    void autoModeStoresAddedAndMailsTheOptInLink() {
        settings("https://play.google.com/apps/testing/az.booqi", "");
        assertThat(service.request(new AndroidTesterService.RequestIn(" A@B.az ", "Aysel", "staff_invite", null), "1.1.1.1")).isTrue();
        verify(jdbc).update(contains("'ADDED'"), eq("a@b.az"), eq("Aysel"), eq("STAFF_INVITE"), eq("BUSINESS"));
        verify(messages).sendAndroidTesterReady("a@b.az", "Aysel", "https://play.google.com/apps/testing/az.booqi");
    }

    @Test
    void queueModeStoresPendingAndSendsNothing() {
        settings("", "https://play.google.com/store/apps/details?id=az.booqi");
        service.request(new AndroidTesterService.RequestIn("a@b.az", null, "nonsense", null), "1.1.1.1");
        verify(jdbc).update(contains("'PENDING'"), eq("a@b.az"), eq(null), eq("OTHER"), eq("BUSINESS"));
        verify(messages, never()).sendAndroidTesterReady(anyString(), any(), anyString());
    }

    @Test
    void repeatRequestIsIdempotentAndResendsOnlyAddedAfterTenMinutes() {
        settings("", "https://store");
        existing("PENDING", true);
        service.request(new AndroidTesterService.RequestIn("a@b.az", null, null, null), "2.2.2.2");
        existing("ADDED", false);
        service.request(new AndroidTesterService.RequestIn("a@b.az", null, null, null), "2.2.2.2");
        verify(messages, never()).sendAndroidTesterReady(anyString(), any(), anyString());
        verify(jdbc, never()).update(contains("INSERT"), any(Object[].class));

        existing("ADDED", true);
        service.request(new AndroidTesterService.RequestIn("a@b.az", null, null, null), "2.2.2.2");
        verify(messages).sendAndroidTesterReady("a@b.az", "Aysel", "https://store");
    }

    @Test
    void invalidEmailAndRateLimitAreSilentlyIgnored() {
        settings("", "");
        assertThat(service.request(new AndroidTesterService.RequestIn("nope", null, null, null), "3.3.3.3")).isFalse();
        for (int i = 0; i < AndroidTesterService.PER_MINUTE; i++) service.allow("4.4.4.4");
        assertThat(service.request(new AndroidTesterService.RequestIn("a@b.az", null, null, null), "4.4.4.4")).isFalse();
    }

    @Test
    void markAddedIs409WhenThereIsNoLinkToSend() {
        settings("", "");
        when(jdbc.queryForList(contains("WHERE id"), eq(7L)))
                .thenReturn(List.of(Map.of("id", 7L, "email", "a@b.az", "name", "Aysel", "status", "PENDING")));
        assertThatThrownBy(() -> service.markAdded(7L))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("app.android_url boşdur");
        verify(messages, never()).sendAndroidTesterReady(anyString(), any(), anyString());

        settings("", "https://store");
        service.markAdded(7L);
        verify(messages).sendAndroidTesterReady("a@b.az", "Aysel", "https://store");
    }

    @Test
    void customerAppUsesCustomerStoreLinkInQueueMode() {
        settings("", "https://play.google.com/biz");
        when(jdbc.queryForList(anyString(), eq(String.class), eq("app.customer_android_optin_url"))).thenReturn(List.of(""));
        when(jdbc.queryForList(anyString(), eq(String.class), eq("app.customer_android_url"))).thenReturn(List.of("https://play.google.com/cust"));
        when(jdbc.queryForList(contains("lower(email)"), eq("a@b.az"), eq("CUSTOMER")))
                .thenReturn(List.of(Map.of("id", 8L, "status", "ADDED", "name", "Aysel", "due", true)));
        service.request(new AndroidTesterService.RequestIn("a@b.az", "Aysel", "OTHER", "customer"), "7.7.7.7");
        org.mockito.Mockito.verify(messages).sendAndroidTesterReady("a@b.az", "Aysel", "https://play.google.com/cust");
    }

    @Test
    void queueQuietlyStoresPendingWithoutMailWhenNoOptin() {
        settings("", "https://store");
        service.queueQuietly(" A@B.az ", "Aysel", "business", "staff_invite");
        verify(jdbc).update(contains("ON CONFLICT DO NOTHING"), eq("a@b.az"), eq("Aysel"), eq("STAFF_INVITE"), eq("BUSINESS"));
        verify(messages, never()).sendAndroidTesterReady(anyString(), any(), anyString());
    }

    @Test
    void queueQuietlyDoesNothingWhenOptinSetOrEmailBad() {
        settings("https://optin", "");
        service.queueQuietly("a@b.az", null, "BUSINESS", "OWNER");
        settings("", "");
        service.queueQuietly("nope", null, "BUSINESS", "OWNER");
        verify(jdbc, never()).update(contains("INSERT"), any(Object[].class));
    }

    @Test
    void queueQuietlyUsesCustomerOptinForCustomerApp() {
        settings("https://biz-optin", "");
        when(jdbc.queryForList(anyString(), eq(String.class), eq("app.customer_android_optin_url"))).thenReturn(List.of(""));
        service.queueQuietly("a@b.az", null, "CUSTOMER", null);
        verify(jdbc).update(contains("ON CONFLICT"), eq("a@b.az"), eq(null), eq("OTHER"), eq("CUSTOMER"));
    }

    @Test
    void queueQuietlyNeverThrows() {
        settings("", "");
        when(jdbc.update(contains("INSERT"), any(Object[].class))).thenThrow(new RuntimeException("db down"));
        service.queueQuietly("a@b.az", null, "BUSINESS", "OWNER");
    }
}
