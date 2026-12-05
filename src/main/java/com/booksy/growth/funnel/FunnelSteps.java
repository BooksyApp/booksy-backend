package com.booksy.growth.funnel;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The salon acquisition funnel, in order. A CLIENT step is reported by the apps / landing page
 * (anonymous, counted by distinct anonId); a SERVER step is counted from the system's own tables and
 * is never taken from a client. A step that is not "main" is shown beside the funnel (a side exit
 * such as the demo or login tap) and is not part of the step-to-step conversion chain.
 */
public final class FunnelSteps {

    public enum Kind { CLIENT, SERVER }

    public record Step(String key, Kind kind, boolean main) {}

    public static final List<Step> ALL = List.of(
            new Step("landing_view", Kind.CLIENT, true),
            new Step("landing_cta_click", Kind.CLIENT, true),
            new Step("app_open", Kind.CLIENT, true),
            new Step("welcome_shown", Kind.CLIENT, true),
            new Step("welcome_register_tap", Kind.CLIENT, true),
            new Step("register_form_started", Kind.CLIENT, true),
            new Step("register_form_submitted", Kind.CLIENT, true),
            new Step("signup_created", Kind.SERVER, true),
            new Step("email_code_sent", Kind.SERVER, true),
            new Step("email_verified", Kind.SERVER, true),
            new Step("business_created", Kind.SERVER, true),
            new Step("application_approved", Kind.SERVER, true),
            new Step("first_staff_invited", Kind.SERVER, true),
            new Step("first_booking_received", Kind.SERVER, true),
            new Step("welcome_demo_tap", Kind.CLIENT, false),
            new Step("welcome_login_tap", Kind.CLIENT, false),
            new Step("login_failed_shown", Kind.CLIENT, false),
            new Step("login_failed_register_tap", Kind.CLIENT, false),
            new Step("application_rejected", Kind.SERVER, false),
            // Assisted onboarding runs beside the self-serve funnel: the team creates the salon, the owner claims it.
            new Step("assisted_created", Kind.SERVER, false),
            new Step("assisted_claimed", Kind.SERVER, false));

    public static final Map<String, Step> BY_KEY =
            ALL.stream().collect(Collectors.toUnmodifiableMap(Step::key, Function.identity()));

    /** The only event names a client may send. */
    public static final Set<String> CLIENT_EVENTS = ALL.stream().filter(s -> s.kind() == Kind.CLIENT)
            .map(Step::key).collect(Collectors.toUnmodifiableSet());

    public static final Set<String> APPS = Set.of("ios_business", "android_business", "web_business", "landing");

    /** The customer site (apps/web in customer-new-app). Its events never mix with the salon funnel above. */
    public static final String CUSTOMER_APP = "web_customer";

    /** The customer mobile apps (apps/mobile in customer-new-app). Same vocabulary as the site, plus app_open / login_done. */
    public static final String CUSTOMER_IOS = "ios_customer";
    public static final String CUSTOMER_ANDROID = "android_customer";
    public static final Set<String> CUSTOMER_APPS = Set.of(CUSTOMER_APP, CUSTOMER_IOS, CUSTOMER_ANDROID);
    /** SQL list of every customer-side app, to keep them out of the salon funnel and salon device views. */
    public static final String CUSTOMER_APPS_SQL = "('web_customer', 'ios_customer', 'android_customer')";

    /** The customer journey on the web, in order; all CLIENT steps counted by distinct anonId. Key, Azerbaijani label. */
    public static final List<String[]> CUSTOMER_STEPS = List.of(
            new String[] {"landing_view", "Ana səhifə"},
            new String[] {"search_view", "Axtarış"},
            new String[] {"salon_view", "Salon səhifəsi"},
            new String[] {"slot_selected", "Vaxt seçildi"},
            new String[] {"checkout_started", "Rezerv təsdiqi"},
            new String[] {"booking_created", "Rezerv yaradıldı"});

    /** Account steps beside the booking chain (shown, not part of the conversion chain). */
    public static final List<String[]> CUSTOMER_SIDE_STEPS = List.of(
            new String[] {"signup_started", "Qeydiyyata başladı"},
            new String[] {"signup_done", "Qeydiyyat tamamlandı"});

    /** The only event names the customer site may send. */
    public static final Set<String> CUSTOMER_EVENTS = java.util.stream.Stream
            .concat(CUSTOMER_STEPS.stream(), CUSTOMER_SIDE_STEPS.stream())
            .map(a -> a[0]).collect(Collectors.toUnmodifiableSet());

    /** Events only the mobile apps send, on top of {@link #CUSTOMER_EVENTS}. */
    public static final Set<String> CUSTOMER_APP_ONLY_EVENTS = Set.of("app_open", "login_done");

    /** The only event names a customer mobile app may send. */
    public static final Set<String> CUSTOMER_MOBILE_EVENTS = java.util.stream.Stream
            .concat(CUSTOMER_EVENTS.stream(), CUSTOMER_APP_ONLY_EVENTS.stream())
            .collect(Collectors.toUnmodifiableSet());

    private FunnelSteps() {}
}
