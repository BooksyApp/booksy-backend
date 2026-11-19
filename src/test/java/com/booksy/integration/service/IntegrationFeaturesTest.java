package com.booksy.integration.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.booksy.platform.admin.FeatureFlagService;
import com.booksy.platform.admin.HelpArticleService;
import com.booksy.platform.settings.IntegrationSwitches;

/**
 * White-label domains, the integrations marketplace, the data feeds and the help center, against a real
 * database: tenant isolation of the feeds, paging, the paid-plan gate and the certificate question.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude=" +
                        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class IntegrationFeaturesTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired FeatureFlagService flags;
    @Autowired ExtFeedService feeds;
    @Autowired IntegrationSwitches switches;
    @Autowired IntegrationCatalogService catalog;
    @Autowired HelpArticleService help;

    private static final long OWNER = 9501L;
    private static final long A = 9511L;
    private static final long B = 9512L;

    private static final java.util.concurrent.atomic.AtomicReference<List<String>> CNAMES =
            new java.util.concurrent.atomic.AtomicReference<>(List.of());
    private final DnsLookup dns = new DnsLookup() {
        @Override public List<String> cnames(String name) { return CNAMES.get(); }
        @Override public List<String> addresses(String name) { return List.of(); }
    };

    private WhiteLabelService whiteLabel() {
        return new WhiteLabelService(jdbc, flags, dns, "custom.getbooqi.tech");
    }

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO users (id, email, password_hash) VALUES (?, 'o-" + OWNER + "@test.invalid', 'x') ON CONFLICT (id) DO NOTHING", OWNER);
        jdbc.update("INSERT INTO businesses (id, name, status, owner_id, public_code) VALUES (?, 'Salon A', 'ACTIVE', ?, '951101') ON CONFLICT (id) DO NOTHING", A, OWNER);
        jdbc.update("INSERT INTO businesses (id, name, status, owner_id, public_code) VALUES (?, 'Salon B', 'ACTIVE', ?, '951201') ON CONFLICT (id) DO NOTHING", B, OWNER);
        jdbc.update("DELETE FROM business_domains WHERE business_id IN (?, ?)", A, B);
        jdbc.update("DELETE FROM feature_flags WHERE flag_key = 'white_label' AND scope_type = 'business'");
        jdbc.update("DELETE FROM clients WHERE business_id IN (?, ?)", A, B);
        jdbc.update("DELETE FROM sales WHERE business_id IN (?, ?)", A, B);
        jdbc.update("DELETE FROM platform_settings WHERE key LIKE 'integration.%'");
    }

    private void planFor(long business) {
        flags.set("test", WhiteLabelService.FLAG, "business", String.valueOf(business), true, null);
    }

    // ---- white label ------------------------------------------------------------------------------------

    @Test
    void theDomainIsAPaidPlanFeature() {
        assertThatThrownBy(() -> whiteLabel().setDomain(A, "book.salon-a.az"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(402));
        assertThat(whiteLabel().view(A)).containsEntry("available", false);
    }

    @Test
    void ownDomainIsServedOnlyAfterItsDnsIsVerifiedAndWhileThePlanHasIt() {
        planFor(A);
        WhiteLabelService wl = whiteLabel();
        wl.setDomain(A, "https://Book.Salon-A.az/");
        assertThat(wl.view(A)).containsEntry("domain", "book.salon-a.az").containsEntry("status", "PENDING");
        assertThat(wl.allowed("book.salon-a.az")).as("pending is not served").isFalse();
        assertThat(wl.resolve("book.salon-a.az")).isEmpty();

        CNAMES.set(List.of("somewhere-else.example.com"));
        assertThat(wl.verify(A)).containsEntry("status", "FAILED");
        assertThat(wl.allowed("book.salon-a.az")).isFalse();

        CNAMES.set(List.of("custom.getbooqi.tech"));
        assertThat(wl.verify(A)).containsEntry("status", "VERIFIED");
        assertThat(wl.allowed("BOOK.salon-a.az")).isTrue();
        Map<String, Object> hit = wl.resolve("book.salon-a.az").orElseThrow();
        assertThat(String.valueOf(hit.get("slug"))).isEqualTo("salon-a_951101");

        // The plan lapses: the certificate and the page stop, the row stays.
        flags.set("test", WhiteLabelService.FLAG, "business", String.valueOf(A), false, null);
        assertThat(wl.allowed("book.salon-a.az")).isFalse();
        assertThat(wl.resolve("book.salon-a.az")).isEmpty();
    }

    @Test
    void aDomainBelongsToOneSalon_andBooqiNamesAreRefused() {
        planFor(A);
        planFor(B);
        WhiteLabelService wl = whiteLabel();
        wl.setDomain(A, "book.shared.az");
        assertThatThrownBy(() -> wl.setDomain(B, "book.shared.az"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThatThrownBy(() -> wl.setDomain(B, "evil.getbooqi.tech")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> wl.setDomain(B, "10.0.0.1")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> wl.setDomain(B, "not a domain")).isInstanceOf(ResponseStatusException.class);
        assertThat(wl.allowed(null)).isFalse();
        assertThat(wl.allowed("unknown.example.com")).isFalse();
    }

    // ---- data feeds ---------------------------------------------------------------------------------------

    private void client(long biz, String first, String last, String updated) {
        jdbc.update("INSERT INTO clients (business_id, first_name, last_name, email, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?::timestamp, ?::timestamp)", biz, first, last, first.toLowerCase() + "@x.invalid", updated, updated);
    }

    @Test
    void aFeedNeverReturnsAnotherSalonsRows() {
        client(A, "Aysel", "A", "2026-11-01 10:00:00");
        client(B, "Bahar", "B", "2026-11-01 10:00:00");
        jdbc.update("INSERT INTO sales (business_id, sale_date, subtotal, total, status) VALUES (?, '2026-11-02', 10, 10, 'COMPLETED')", B);

        List<Map<String, Object>> a = feeds.page(A, "clients", null, null, null, null, null).rows();
        assertThat(a).extracting(r -> r.get("firstName")).containsExactly("Aysel");
        assertThat(feeds.page(A, "sales", null, null, null, null, null).rows()).isEmpty();
        assertThat(feeds.page(B, "sales", null, null, null, null, null).rows()).hasSize(1);
    }

    @Test
    void updatedSinceAndTheCursorWalkEveryRowOnce() {
        for (int i = 0; i < 5; i++) client(A, "C" + i, "x", "2026-11-0" + (i + 1) + " 09:00:00");
        // two rows sharing one timestamp must not be skipped or repeated across pages
        client(A, "Tie1", "x", "2026-11-10 09:00:00");
        client(A, "Tie2", "x", "2026-11-10 09:00:00");

        ExtFeedService.Page p1 = feeds.page(A, "clients", null, null, null, null, 3);
        assertThat(p1.rows()).hasSize(3);
        assertThat(p1.next()).isNotNull();
        ExtFeedService.Page p2 = feeds.page(A, "clients", null, null, null, p1.next(), 3);
        ExtFeedService.Page p3 = feeds.page(A, "clients", null, null, null, p2.next(), 3);
        List<Object> names = new java.util.ArrayList<>();
        for (ExtFeedService.Page p : List.of(p1, p2, p3)) p.rows().forEach(r -> names.add(r.get("firstName")));
        assertThat(names).containsExactly("C0", "C1", "C2", "C3", "C4", "Tie1", "Tie2");
        assertThat(p3.next()).isNull();

        List<Map<String, Object>> since = feeds.page(A, "clients", null, null,
                OffsetDateTime.parse("2026-11-04T00:00:00Z"), null, null).rows();
        assertThat(since).extracting(r -> r.get("firstName")).containsExactly("C3", "C4", "Tie1", "Tie2");
        assertThatThrownBy(() -> feeds.page(A, "clients", null, null, null, "garbage", null))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> feeds.page(A, "nope", null, null, null, null, null)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void csvDefusesFormulasAndKeepsPhoneNumbers() {
        assertThat(ExtFeedService.cell("=HYPERLINK(\"x\")")).isEqualTo("\"'=HYPERLINK(\"\"x\"\")\"");
        assertThat(ExtFeedService.cell("@SUM(A1)")).isEqualTo("'@SUM(A1)");
        assertThat(ExtFeedService.cell("+994 50 000 00 01")).isEqualTo("+994 50 000 00 01");
        assertThat(ExtFeedService.cell("a,b")).isEqualTo("\"a,b\"");
        assertThat(ExtFeedService.cell(new java.math.BigDecimal("-12.50"))).isEqualTo("-12.50");
        assertThat(ExtFeedService.cell(null)).isEmpty();
        assertThat(ExtFeedService.csv(List.of(), ExtFeedService.header("staff"))).startsWith("id,name,position,active,updatedAt");
    }

    // ---- marketplace ----------------------------------------------------------------------------------------

    @Test
    void ownTrackingIdsAreValidatedSavedAndHiddenWhileSwitchedOff() {
        assertThatThrownBy(() -> catalog.saveTracking(A, "abc", "")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> catalog.saveTracking(A, "", "<script>")).isInstanceOf(ResponseStatusException.class);
        Map<String, Object> saved = catalog.saveTracking(A, "1234567890", "g-abcd123456");
        assertThat(saved).containsEntry("metaPixelId", "1234567890").containsEntry("gaMeasurementId", "G-ABCD123456");
        assertThat(catalog.publicTracking(B)).containsEntry("metaPixelId", null);
        assertThat(catalog.publicTracking(A)).containsEntry("metaPixelId", "1234567890");

        switches.set("test", "tracking", false);
        assertThat(catalog.publicTracking(A)).containsEntry("metaPixelId", null);
        assertThatThrownBy(() -> catalog.saveTracking(A, "1234567890", "")).isInstanceOf(ResponseStatusException.class);
        switches.set("test", "tracking", true);

        assertThat(catalog.saveTracking(A, "", "")).containsEntry("metaPixelId", null);
    }

    @Test
    void theCatalogListsEveryIntegrationAndTheGlobalSwitchShowsInIt() {
        switches.set("test", "webhooks", false);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> cards = (List<Map<String, Object>>) catalog.catalog(A).get("integrations");
        assertThat(cards).extracting(c -> c.get("key")).containsExactlyElementsOf(
                List.of("google_calendar", "apple_calendar", "webhooks", "zapier_make", "api_keys", "data_feeds", "tracking", "social_book"));
        assertThat(cards).filteredOn(c -> "webhooks".equals(c.get("key"))).singleElement()
                .satisfies(c -> assertThat(c).containsEntry("enabled", false));
        assertThat(cards).filteredOn(c -> "api_keys".equals(c.get("key"))).singleElement()
                .satisfies(c -> assertThat(c).containsEntry("enabled", true).containsEntry("connected", false));
    }

    // ---- help center --------------------------------------------------------------------------------------------

    @Test
    void helpShowsPublishedArticlesOnly_fallsBackToAzerbaijani_andSearches() {
        jdbc.update("DELETE FROM help_articles WHERE slug LIKE 'zz-test-%'");
        help.create("t", Map.of("audience", "salon", "category", "start", "slug", "zz-test-one", "locale", "az",
                "title", "Birinci", "body", "## Salam\n\nPlanşet axtarışı", "published", true));
        help.create("t", Map.of("audience", "salon", "category", "start", "slug", "zz-test-one", "locale", "en",
                "title", "First", "body", "Hello tablet", "published", true));
        help.create("t", Map.of("audience", "salon", "category", "start", "slug", "zz-test-draft", "locale", "az",
                "title", "Qaralama", "body", "gizli", "published", false));

        List<Map<String, Object>> en = help.publicView("salon", "en", "tablet", null);
        assertThat(en).extracting(r -> r.get("title")).containsExactly("First");
        List<Map<String, Object>> ru = help.publicView("salon", "ru", "planşet", null);
        assertThat(ru).extracting(r -> r.get("title")).containsExactly("Birinci");
        assertThat(help.publicView("salon", "az", "gizli", null)).isEmpty();
        assertThat(help.publicView("salon", "az", null, "zz-test-one").get(0).get("body")).isEqualTo("## Salam\n\nPlanşet axtarışı");
        assertThat(help.publicView("customer", "az", "zz-test", null)).isEmpty();
        // 12 seeded starter articles, all Azerbaijani, published
        assertThat(help.publicView("customer", "az", null, null)).hasSizeGreaterThanOrEqualTo(5);
        assertThat(help.publicView("salon", "az", null, null)).hasSizeGreaterThanOrEqualTo(7);
        assertThatThrownBy(() -> help.publicView("nobody", "az", null, null)).isInstanceOf(ResponseStatusException.class);
    }
}
