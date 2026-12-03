package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.booksy.notification.controller.DeviceTokenController;
import com.booksy.notification.model.DeviceToken;
import com.booksy.notification.repository.DeviceTokenRepository;

/** MULTI-ROLE regression 7: one e-mail that is a customer and salon staff gets each push on the right app only. */
class MultiRolePushIsolationTest {

    private static final String SUB_BUSINESS = "{\"endpoint\":\"https://push.example/biz\",\"keys\":{}}";
    private static final String SUB_CUSTOMER = "{\"endpoint\":\"https://push.example/cust\",\"keys\":{}}";

    private static DeviceToken device(String token, String platform, String app) {
        DeviceToken d = new DeviceToken();
        d.setOwnerEmail("dual@x.test");
        d.setToken(token);
        d.setPlatform(platform);
        d.setApp(app);
        return d;
    }

    @Test
    void customerPushSkipsTheBusinessAppsDevices() {
        PushNotificationSender sender = new PushNotificationSender();
        DeviceTokenRepository repo = mock(DeviceTokenRepository.class);
        WebPushService web = mock(WebPushService.class);
        NativePushSender nativePush = mock(NativePushSender.class);
        ReflectionTestUtils.setField(sender, "deviceTokens", repo);
        ReflectionTestUtils.setField(sender, "webPush", web);
        ReflectionTestUtils.setField(sender, "nativePush", nativePush);
        when(web.send(anyString(), any(), any())).thenReturn(201);
        when(nativePush.sendAndroid(anyString(), any(), any(), any(), any())).thenReturn(NativePushSender.Outcome.SENT);
        when(repo.findByOwnerEmailAndActiveTrue("dual@x.test")).thenReturn(List.of(
                device(SUB_BUSINESS, "WEB", "BUSINESS"),            // the salon panel in a browser
                device("fcm-business", "ANDROID", "BUSINESS"),      // the Business app
                device(SUB_CUSTOMER, "WEB", "CUSTOMER"),            // the customer site
                device("fcm-customer", "ANDROID", "CUSTOMER")));    // the customer app

        sender.sendToCustomer("dual@x.test", "bookings", "T", "B", "T", "B", Map.of());

        verify(web, never()).send(eq(SUB_BUSINESS), any(), any());
        verify(web).send(eq(SUB_CUSTOMER), any(), any());
        verify(nativePush, never()).sendAndroid(eq("fcm-business"), any(), any(), any(), any());
        verify(nativePush).sendAndroid(eq("fcm-customer"), any(), any(), any(), any());
    }

    @Test
    void reminderChannelChoiceIgnoresBusinessDevices() {
        PushNotificationSender sender = new PushNotificationSender();
        assertThat(sender.canReach(device(SUB_BUSINESS, "WEB", "BUSINESS"))).isFalse();
        assertThat(sender.canReach(device(SUB_CUSTOMER, "WEB", "CUSTOMER"))).isTrue();
    }

    @Test
    void anUnmarkedRegistrationFollowsTheSignedInContext() {
        assertThat(DeviceTokenController.appOf(null, "web")).isEqualTo("CUSTOMER");
        assertThat(DeviceTokenController.appOf("", "hub")).isEqualTo("BUSINESS");
        assertThat(DeviceTokenController.appOf(null, null)).isEqualTo("BUSINESS");   // as before
        assertThat(DeviceTokenController.appOf("CUSTOMER", "hub")).isEqualTo("CUSTOMER");   // the client's own marker wins
    }
}
