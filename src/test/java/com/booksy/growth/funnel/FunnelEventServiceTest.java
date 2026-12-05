package com.booksy.growth.funnel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class FunnelEventServiceTest {

    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    FunnelEventService service = new FunnelEventService(jdbc);
    static final String ANON = UUID.randomUUID().toString();

    static FunnelEventService.EventIn ev(String event, String app, String anon) {
        return new FunnelEventService.EventIn(event, app, anon, "1.4.0", "ios", "instagram", "ig", "social", "dec_launch");
    }

    @Test
    void storesAWhitelistedEvent() {
        assertThat(service.ingest(ev("welcome_shown", "ios_business", ANON), "1.1.1.1")).isTrue();
        verify(jdbc).update(anyString(), eq("welcome_shown"), eq("ios_business"), eq("ios"), eq("1.4.0"),
                eq(UUID.fromString(ANON)), eq("instagram"), eq("ig"), eq("social"), eq("dec_launch"), eq("OTHER"), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull());
    }

    @Test
    void newOptionalFieldsAreValidatedAndOldPayloadsStillAccepted() {
        String sid = UUID.randomUUID().toString();
        String salon = UUID.randomUUID().toString();
        var in = new FunnelEventService.EventIn("salon_view", "web_customer", ANON, null, null, null, null, null, null, null,
                "IOS", "safari", "Mobile", sid, salon);
        assertThat(service.ingest(in, "1.1.1.1")).isTrue();
        verify(jdbc).update(anyString(), eq("salon_view"), eq("web_customer"), isNull(), isNull(), eq(UUID.fromString(ANON)),
                isNull(), isNull(), isNull(), isNull(), eq("OTHER"), isNull(),
                eq("iOS"), eq("Safari"), eq("mobile"), eq(UUID.fromString(sid)), eq(UUID.fromString(salon)));
    }

    @Test
    void junkBeaconFieldsBecomeNullAndSalonIdIsOnlyReadOnSalonView() {
        var junk = new FunnelEventService.EventIn("search_view", "web_customer", ANON, null, null, null, null, null, null, null,
                "<script>", "x".repeat(50), "fridge", "not-a-uuid", UUID.randomUUID().toString());
        assertThat(service.ingest(junk, "2.2.2.2")).isTrue();
        verify(jdbc).update(anyString(), eq("search_view"), eq("web_customer"), isNull(), isNull(), eq(UUID.fromString(ANON)),
                isNull(), isNull(), isNull(), isNull(), eq("OTHER"), isNull(),
                isNull(), isNull(), isNull(), isNull(), isNull());
    }

    @Test
    void userAgentIsParsedOnlyWhenTheClientSentNothing() {
        var in = new FunnelEventService.EventIn("landing_view", "web_customer", ANON, null, null, null, null, null, null, null,
                null, null, null, null, null);
        assertThat(service.ingest(in, "3.3.3.3", "Mozilla/5.0 (Windows NT 10.0) Chrome/126.0 Safari/537.36")).isTrue();
        verify(jdbc).update(anyString(), eq("landing_view"), eq("web_customer"), isNull(), isNull(), eq(UUID.fromString(ANON)),
                isNull(), isNull(), isNull(), isNull(), eq("OTHER"), isNull(),
                eq("Windows"), eq("Chrome"), eq("desktop"), isNull(), isNull());
    }

    @Test
    void dropsUnknownEventsAppsAndServerStepsSentByAClient() {
        assertThat(service.ingest(ev("signup_created", "ios_business", ANON), "1.1.1.1")).isFalse();
        assertThat(service.ingest(ev("hack", "ios_business", ANON), "1.1.1.1")).isFalse();
        assertThat(service.ingest(ev("app_open", "ios_pos", ANON), "1.1.1.1")).isFalse();
        assertThat(service.ingest(ev("app_open", "ios_business", "not-a-uuid"), "1.1.1.1")).isFalse();
        assertThat(service.ingest(ev(null, null, null), "1.1.1.1")).isFalse();
        assertThat(service.ingest(null, "1.1.1.1")).isFalse();
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void capsTwentyEventsAMinutePerIp() {
        for (int i = 0; i < FunnelEventService.PER_MINUTE; i++) {
            assertThat(service.ingest(ev("app_open", "android_business", ANON), "9.9.9.9")).isTrue();
        }
        assertThat(service.ingest(ev("app_open", "android_business", ANON), "9.9.9.9")).isFalse();
        assertThat(service.ingest(ev("app_open", "android_business", ANON), "8.8.8.8")).isTrue();
        verify(jdbc, times(FunnelEventService.PER_MINUTE + 1)).update(anyString(), any(Object[].class));
    }

    @Test
    void freeTextThatCouldBePersonalIsNotStored() {
        assertThat(FunnelEventService.tag("Instagram")).isEqualTo("instagram");
        assertThat(FunnelEventService.tag("aysel@mail.az")).isNull();
        assertThat(FunnelEventService.tag("0501234567")).isNull();
        assertThat(FunnelEventService.tag("hello world")).isNull();
        assertThat(FunnelEventService.tag("x".repeat(65))).isNull();
    }

    @Test
    void customerMobileAppsAcceptCustomerEventsPlusAppOpenAndLogin() {
        for (String app : new String[] {"ios_customer", "android_customer"}) {
            for (String e : new String[] {"app_open", "login_done", "landing_view", "search_view", "salon_view", "slot_selected",
                    "checkout_started", "booking_created", "signup_started", "signup_done"}) {
                assertThat(service.ingest(new FunnelEventService.EventIn(e, app, ANON, "2.0.15", "ios", null, null, null, null, null,
                        "iOS", null, "mobile", UUID.randomUUID().toString(), null), "9.9.9.9")).as(app + "/" + e).isTrue();
            }
        }
    }

    @Test
    void webCustomerStillRejectsMobileOnlyEventsAndMobileRejectsSalonEvents() {
        assertThat(service.ingest(ev("app_open", "web_customer", ANON), "8.8.8.8")).isFalse();
        assertThat(service.ingest(ev("login_done", "web_customer", ANON), "8.8.8.8")).isFalse();
        assertThat(service.ingest(ev("welcome_shown", "ios_customer", ANON), "8.8.8.8")).isFalse();
        assertThat(service.ingest(ev("signup_created", "android_customer", ANON), "8.8.8.8")).isFalse();
        assertThat(service.ingest(ev("app_open", "windows_customer", ANON), "8.8.8.8")).isFalse();
    }
}
