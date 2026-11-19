package com.booksy.growth.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.booksy.business.api.SalonSlugs;
import com.booksy.growth.service.CampaignLinks;
import com.booksy.growth.service.MarketingCampaignService;

/** FG-B-07: a campaign link counts the click for its recipient and lands on the sending salon only. */
@Testcontainers(disabledWithoutDocker = true)
class CampaignClickTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    JdbcTemplate jdbc;
    CampaignLinks links;
    CampaignClickController controller;
    MarketingCampaignService service;
    long campaign;
    long r1;
    long r2;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()));
        jdbc.execute("DROP TABLE IF EXISTS marketing_campaign_recipients, marketing_campaigns, businesses, appointments, sales");
        jdbc.execute("CREATE TABLE businesses (id BIGSERIAL PRIMARY KEY, name VARCHAR(100), public_id UUID DEFAULT gen_random_uuid())");
        jdbc.execute("CREATE TABLE appointments (id BIGSERIAL PRIMARY KEY, business_id BIGINT, client_id BIGINT, status VARCHAR(20), created_at TIMESTAMP DEFAULT now())");
        jdbc.execute("CREATE TABLE sales (id BIGSERIAL PRIMARY KEY, business_id BIGINT, client_id BIGINT, status VARCHAR(20), total NUMERIC, created_at TIMESTAMP DEFAULT now())");
        jdbc.execute("CREATE TABLE marketing_campaigns (id BIGSERIAL PRIMARY KEY, business_id BIGINT)");
        jdbc.execute("CREATE TABLE marketing_campaign_recipients (id BIGSERIAL PRIMARY KEY, campaign_id BIGINT, client_id BIGINT, "
                + "status VARCHAR(20) DEFAULT 'QUEUED', sent_at TIMESTAMP, click_count INT NOT NULL DEFAULT 0, "
                + "first_clicked_at TIMESTAMP, last_clicked_at TIMESTAMP)");
        long biz = jdbc.queryForObject("INSERT INTO businesses (name) VALUES ('Aysel') RETURNING id", Long.class);
        campaign = jdbc.queryForObject("INSERT INTO marketing_campaigns (business_id) VALUES (?) RETURNING id", Long.class, biz);
        r1 = jdbc.queryForObject("INSERT INTO marketing_campaign_recipients (campaign_id, client_id, status, sent_at) VALUES (?, 1, 'SENT', now() - interval '1 hour') RETURNING id", Long.class, campaign);
        r2 = jdbc.queryForObject("INSERT INTO marketing_campaign_recipients (campaign_id, client_id, status, sent_at) VALUES (?, 2, 'SENT', now() - interval '1 hour') RETURNING id", Long.class, campaign);
        SalonSlugs slugs = mock(SalonSlugs.class);
        when(slugs.slugFor(biz)).thenReturn(Optional.of("aysel_ab12cd"));
        links = new CampaignLinks("test-secret", "https://staging.example");
        controller = new CampaignClickController(links, jdbc, slugs);
        service = new MarketingCampaignService(jdbc);
        // client 1 books after the message.
        jdbc.update("INSERT INTO appointments (business_id, client_id, status) VALUES (?, 1, 'CONFIRMED')", biz);
    }

    private String token(long recipient) {
        String url = links.url(recipient);
        return url.substring(url.lastIndexOf('/') + 1);
    }

    @Test
    void aClickIsCountedAndRedirectsToTheSendingSalonOnly() {
        var res = controller.click(token(r1));
        controller.click(token(r1));

        assertThat(res.getStatusCode().value()).isEqualTo(302);
        assertThat(res.getHeaders().getLocation().toString()).isEqualTo("https://staging.example/salon/aysel_ab12cd?src=campaign");
        Map<String, Object> out = service.results(jdbc.queryForObject("SELECT business_id FROM marketing_campaigns WHERE id = ?", Long.class, campaign), campaign);
        assertThat(((Number) out.get("clicked")).intValue()).isEqualTo(1);   // one person
        assertThat(((Number) out.get("clicks")).intValue()).isEqualTo(2);    // two opens
        assertThat(((Number) out.get("bookings")).intValue()).isEqualTo(1);
        assertThat(((Number) out.get("sent")).intValue()).isEqualTo(2);
    }

    @Test
    void aTamperedOrForeignTokenCountsNothingAndGoesHome() {
        String good = token(r2);
        String forged = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(String.valueOf(r1).getBytes())
                + good.substring(good.indexOf('.'));   // r1's id with r2's signature
        var res = controller.click(forged);

        assertThat(res.getHeaders().getLocation().toString()).isEqualTo("https://staging.example/");
        assertThat(controller.click("garbage").getHeaders().getLocation().toString()).isEqualTo("https://staging.example/");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(click_count), 0) FROM marketing_campaign_recipients", Integer.class)).isZero();
    }

    @Test
    void aMessageNeverSentCountsNoClick() {
        jdbc.update("UPDATE marketing_campaign_recipients SET status = 'QUEUED' WHERE id = ?", r1);
        controller.click(token(r1));
        assertThat(jdbc.queryForObject("SELECT click_count FROM marketing_campaign_recipients WHERE id = ?", Integer.class, r1)).isZero();
    }
}
