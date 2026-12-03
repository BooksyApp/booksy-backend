package com.booksy.notification.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.notification.dto.BookingNotificationEvent;
import com.booksy.platform.ids.api.PublicIds;

/** Every customer push leaves one inbox row (owner e-mail lower-cased), except the customer's own actions. */
class CustomerInboxTest {

    private static final String SQL = "INSERT INTO inbox_notifications (owner_email, business_id, type, title, body, data) VALUES (?,?,?,?,?,?)";

    private final PushNotificationSender sender = mock(PushNotificationSender.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CustomerPush push = new CustomerPush(sender, mock(CustomerNotificationPrefs.class), mock(PublicIds.class), jdbc);

    private static BookingNotificationEvent event(String type, boolean self) {
        return new BookingNotificationEvent(5L, type, "Ana@Mail.COM", "Ana", null, "Saç", null, "Salon A", "2026-12-01", "10:00",
                "11:00", BigDecimal.TEN, "az", null, null, null, null, null, null, null, self);
    }

    @Test
    void oneRowPerPushWithSameTextAndLowerCasedOwner() {
        push.booking(event("BOOKING_CANCELLED", false), 9L, "t", "b");

        var title = ArgumentCaptor.forClass(String.class);
        var body = ArgumentCaptor.forClass(String.class);
        verify(sender).sendToCustomerNow(eq("Ana@Mail.COM"), eq("bookings"), title.capture(), body.capture(), eq("t"), eq("b"), any());
        ArgumentCaptor<Object> a = ArgumentCaptor.forClass(Object.class);
        verify(jdbc, times(1)).update(eq(SQL), a.capture(), a.capture(), a.capture(), a.capture(), a.capture(), a.capture());
        var v = a.getAllValues();
        assertEquals("ana@mail.com", v.get(0));
        assertEquals(9L, v.get(1));
        assertEquals("BOOKING_CANCELLED", v.get(2));
        assertEquals(title.getValue(), v.get(3));
        assertEquals(body.getValue(), v.get(4));
        assertEquals("Rezerv ləğv edildi", v.get(3));
        assertTrue(String.valueOf(v.get(5)).contains("\"type\":\"BOOKING_CANCELLED\""));
    }

    @Test
    void notWrittenForTheCustomersOwnAction() {
        push.booking(event("BOOKING_CONFIRMED", true), 9L, "t", "b");
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void chatMessageGetsRowWithConversationAndNullSalonWhenUnknown() {
        CustomerNotificationPrefs prefs = mock(CustomerNotificationPrefs.class);
        org.mockito.Mockito.when(prefs.allows(anyString(), anyString(), anyString())).thenReturn(true);
        CustomerPush p = new CustomerPush(sender, prefs, mock(PublicIds.class), jdbc);
        p.newMessage("Bob@x.az", null, "Salon", "c1", "salam");
        ArgumentCaptor<Object> a = ArgumentCaptor.forClass(Object.class);
        verify(jdbc).update(eq(SQL), a.capture(), a.capture(), a.capture(), a.capture(), a.capture(), a.capture());
        assertEquals("bob@x.az", a.getAllValues().get(0));
        assertEquals(null, a.getAllValues().get(1));
        assertTrue(String.valueOf(a.getAllValues().get(5)).contains("\"conversationId\":\"c1\""));
    }

    @Test
    void aFailingInsertNeverBreaksThePush() {
        doThrow(new RuntimeException("db down")).when(jdbc).update(anyString(), any(Object[].class));
        push.inbox("a@b.az", "SHOP_ORDER_READY", "x", "y", Map.of("type", "SHOP_ORDER_READY"), 1L);
    }
}
