package com.booksy.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.security.PublicRoutes;

/**
 * SEC-10: TenantAuthorizationFilter is fail-open — a signed-in request whose salon it
 * cannot work out is passed to the controller unchecked. SEC-02/03/04/07/21 were all
 * routes like that. This test walks every controller route and requires each one to be
 * either public, platform-admin, customer-self-scoped, tenant-resolvable by the filter
 * (path, ?businessId=, a tenant.mappings resource id, or a body businessId), or listed
 * in {@link #SELF_SCOPED} with the reason it is safe. A new route that is none of these
 * fails the build until someone decides how it is authorised.
 */
class TenantRouteCoverageTest {

    /** Reviewed 2026-11-16 (security audit). Key: "METHOD /path/template". */
    static final Map<String, String> SELF_SCOPED = Map.ofEntries(
            Map.entry("GET /api/notifications/device-tokens/web-push-key", "the public VAPID key, the same for everyone; no tenant data"),
            Map.entry("POST /api/payment-confirmation", "body businessId required by the service, checked by the filter"),
            Map.entry("POST /api/referrals/codes", "body businessId required by the service, checked by the filter"),
            Map.entry("POST /api/referrals/use", "body businessId required; service matches it to the code (SEC-21)"),
            Map.entry("GET /api/referrals/codes/{code}", "a referral code is a shareable marketing code"),
            Map.entry("POST /api/notifications/booking-event", "ADMIN only in SecurityConfig (SEC-22)"),
            Map.entry("GET /api/notifications/health", "static UP"),
            Map.entry("GET /api/businesses/panel/{key}",
                    "PanelSalonResolver matches public_id AND (owner_id = caller OR active staff of caller); else 404"),
            Map.entry("POST /api/notifications/device-tokens", "scoped to the caller's own user id"),
            Map.entry("DELETE /api/notifications/device-tokens", "scoped to the caller's own user id"),
            Map.entry("POST /api/uploads", "stored under the caller's own user id; attach checks ownership"),
            Map.entry("POST /api/businesses", "creates the caller's own salon; body ownerId must be the caller"),
            Map.entry("GET /api/clients/sharing", "FG-W5-08: the verified owner's own switch; owner-only in TeamPermissions"),
            Map.entry("PUT /api/clients/sharing", "FG-W5-08: the verified owner's own switch; owner-only in TeamPermissions"),
            Map.entry("GET /api/analytics/owner/branch-comparison",
                    "FG-W5-09: salons come from businesses.owner_id = verified X-User-Id; owner-only in TeamPermissions"),
            // FG-W4-04: the customer's own conversations. Each query is keyed by the verified X-User-Id
            // (customer_user_id) and the thread's public id, so another person's thread is not found.
            Map.entry("POST /api/messaging/salons/{salonId}/conversation", "FG-W4-04: opens the caller's own thread with a salon"),
            Map.entry("GET /api/messaging/conversations", "FG-W4-04: the caller's own threads"),
            Map.entry("GET /api/messaging/conversations/{conversationId}", "FG-W4-04: thread by public id AND customer_user_id"),
            Map.entry("POST /api/messaging/conversations/{conversationId}/messages", "FG-W4-04: thread by public id AND customer_user_id"),
            Map.entry("POST /api/messaging/conversations/{conversationId}/reports", "FG-W4-04: thread by public id AND customer_user_id"),
            Map.entry("GET /api/businesses/owner/{ownerId}", "filter: /owner/{id} must be the caller"),
            Map.entry("GET /api/referrals/codes/owner/{ownerId}", "filter: /owner/{id} must be the caller"),
            Map.entry("GET /api/referral/me", "caller's own platform referral"),
            Map.entry("POST /api/referral/redeem", "caller's own platform referral"),
            Map.entry("GET /api/subscriptions/plans", "public plan catalogue"),
            Map.entry("POST /api/support/tickets", "ticket owned by the caller"),
            Map.entry("GET /api/support/tickets", "caller's own tickets"),
            Map.entry("GET /api/support/tickets/{ref}", "service checks the ticket is the caller's"),
            Map.entry("POST /api/support/tickets/{ref}/replies", "service checks the ticket is the caller's"),
            Map.entry("GET /api/staff", "end users must pass ?businessId= (400 otherwise), then the filter checks it"),
            Map.entry("GET /api/team-permissions", "static permission catalogue"),
            Map.entry("GET /api/team-permissions/groups", "static permission catalogue, grouped"),
            Map.entry("GET /api/team-permissions/presets", "static preset role templates"),
            Map.entry("GET /api/invitations/code/{referralCode}", "invite code lookup for the invitee"),
            // Reviewed 2026-12-02 (PERMS-2026-12): keyed by the verified X-User-Id only, no salon data.
            Map.entry("GET /api/notifications/inbox", "InboxController: the caller's own notifications"),
            Map.entry("GET /api/notifications/inbox/unread-count", "InboxController: the caller's own count"),
            Map.entry("POST /api/notifications/inbox/read", "InboxController: marks the caller's own as read"),
            Map.entry("POST /api/notifications/inbox/{id}/read", "InboxController: row matched by id AND the caller"),
            Map.entry("GET /api/notifications/preferences", "InboxController: the caller's own switches"),
            Map.entry("PUT /api/notifications/preferences", "InboxController: the caller's own switches"),
            Map.entry("GET /api/me/recommendations", "customer web only (AppAudience); the caller's own picks"),
            Map.entry("GET /api/messaging/unread-count", "customer web only; the caller's own threads"),
            Map.entry("POST /api/messaging/conversations/{conversationId}/read", "customer web only; thread by public id AND customer_user_id"),
            Map.entry("POST /api/messaging/read-all", "customer web only; the caller's own threads"),
            Map.entry("PUT /api/invitations/accept/{id}", "accepts for the signed-in invitee's own email"));

    private static final Pattern BUSINESS_IN_PATH = Pattern.compile("/business/\\d+");

    @Test
    void everySignedInRouteHasAKnownTenantRule() throws Exception {
        Properties yml = yaml();
        List<String[]> mappings = new ArrayList<>();
        for (String pair : yml.getProperty("tenant.mappings").split(",")) {
            String[] kv = pair.trim().split(":", 2);
            mappings.add(kv);
        }
        String[] exempt = yml.getProperty("tenant.exempt-prefixes").split(",");

        ClassPathScanningCandidateComponentProvider scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        scan.addIncludeFilter(new AnnotationTypeFilter(org.springframework.stereotype.Controller.class));

        TreeSet<String> unresolved = new TreeSet<>();
        int routes = 0;
        for (BeanDefinition bd : scan.findCandidateComponents("com.booksy")) {
            Class<?> type = Class.forName(bd.getBeanClassName());
            if (isTestClass(type)) continue;   // stub controllers inside other tests
            RequestMapping base = AnnotatedElementUtils.findMergedAnnotation(type, RequestMapping.class);
            String[] bases = base == null || base.path().length == 0 ? new String[] {""} : base.path();
            for (Method m : type.getDeclaredMethods()) {
                RequestMapping rm = AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class);
                if (rm == null) continue;
                String[] paths = rm.path().length == 0 ? new String[] {""} : rm.path();
                RequestMethod[] methods = rm.method().length == 0 ? new RequestMethod[] {RequestMethod.GET} : rm.method();
                for (String b : bases) {
                    for (String p : paths) {
                        for (RequestMethod verb : methods) {
                            routes++;
                            String template = b + p;
                            String key = verb.name() + " " + template;
                            if (!covered(verb.name(), template, m, mappings, exempt) && !SELF_SCOPED.containsKey(key)) {
                                unresolved.add(key + "  (" + type.getSimpleName() + "." + m.getName() + ")");
                            }
                        }
                    }
                }
            }
        }
        assertThat(routes).as("controllers were found").isGreaterThan(300);
        assertThat(unresolved)
                .as("routes with no tenant rule — add a tenant.mappings entry, take ?businessId=, "
                        + "or add a reviewed entry to SELF_SCOPED")
                .isEmpty();
    }

    private static boolean covered(String verb, String template, Method m, List<String[]> mappings, String[] exempt) {
        String path = template.replaceAll("\\{[^}]+}", "1");
        if (PublicRoutes.isPublic(verb, path)) return true;
        if (path.startsWith("/api/admin/") || path.equals("/api/admin")) return true;
        for (String e : exempt) if (!e.isBlank() && path.startsWith(e.trim())) return true;
        if (BUSINESS_IN_PATH.matcher(path).find()) return true;
        if (path.matches("^/api/businesses/\\d+(/.*)?$") || path.matches("^/api/onboarding/\\d+(/.*)?$")) return true;
        for (String[] kv : mappings) {
            if (kv.length == 2 && path.matches("^" + Pattern.quote(kv[0].trim()) + "/\\d+(/.*)?$")) return true;
        }
        for (Parameter p : m.getParameters()) {
            RequestParam rp = p.getAnnotation(RequestParam.class);
            if (rp != null && rp.required() && "businessId".equals(rp.name().isEmpty() ? rp.value() : rp.name())) return true;
            if (rp != null && rp.required() && rp.name().isEmpty() && rp.value().isEmpty() && "businessId".equals(p.getName())) return true;
            if (p.isAnnotationPresent(RequestBody.class) && hasBusinessId(p.getType())) return true;
        }
        return false;
    }

    private static boolean isTestClass(Class<?> type) {
        var src = type.getProtectionDomain().getCodeSource();
        return src != null && src.getLocation() != null && src.getLocation().getPath().contains("test-classes");
    }

    private static boolean hasBusinessId(Class<?> type) {
        if (type.isRecord()) {
            for (var c : type.getRecordComponents()) if (c.getName().equals("businessId")) return true;
        }
        for (Class<?> t = type; t != null && t != Object.class; t = t.getSuperclass()) {
            for (var f : t.getDeclaredFields()) if (f.getName().equals("businessId")) return true;
        }
        return false;
    }

    private static Properties yaml() {
        YamlPropertiesFactoryBean y = new YamlPropertiesFactoryBean();
        y.setResources(new ClassPathResource("application.yml"));
        return y.getObject();
    }
}
