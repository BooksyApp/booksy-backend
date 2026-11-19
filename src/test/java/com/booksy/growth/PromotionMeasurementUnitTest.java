package com.booksy.growth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.growth.service.PromotionBudget;
import com.booksy.growth.service.PromotionTokens;
import com.booksy.growth.service.PromotionTokens.Claims;
import com.booksy.growth.service.TrafficFilter;

/** Signature, bot rules and the pro-rated money: no database needed. */
class PromotionMeasurementUnitTest {

    private PromotionTokens tokens() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(String.class), anyString()))
                .thenReturn(List.of(java.util.Base64.getEncoder().encodeToString(new byte[32])));
        return new PromotionTokens(jdbc);
    }

    @Test
    void aSignedTokenVerifiesAndCarriesItsClaims() {
        PromotionTokens t = tokens();
        String token = t.sign(new Claims(42, "search", 3, 1_700_000_000L, "abc"));
        Claims c = t.verify(token).orElseThrow();
        assertThat(c.promotionId()).isEqualTo(42);
        assertThat(c.placement()).isEqualTo("search");
        assertThat(c.position()).isEqualTo(3);
        assertThat(c.servedAtEpochSec()).isEqualTo(1_700_000_000L);
        assertThat(c.viewerKey()).isEqualTo("abc");
    }

    @Test
    void aTamperedOrForeignTokenIsRefused() {
        PromotionTokens t = tokens();
        String token = t.sign(new Claims(42, "list", 1, 1L, ""));
        String[] p = token.split("\\.");
        String forged = p[0] + "." + java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("43|list|1|1|".getBytes()) + "." + p[2];
        assertThat(t.verify(forged)).isEmpty();
        assertThat(t.verify(token + "x")).isEmpty();
        assertThat(t.verify("garbage")).isEmpty();
        assertThat(t.verify(null)).isEmpty();
        assertThat(t.verify("v1." + p[1] + ".")).isEmpty();
    }

    @Test
    void hashesAreKeyedAndSeparatedByPurpose() {
        PromotionTokens t = tokens();
        assertThat(t.hash("anon", "x")).hasSize(64).isEqualTo(t.hash("anon", "x"))
                .isNotEqualTo(t.hash("user", "x")).doesNotContain("x");
    }

    @Test
    void botsPrefetchAndHeadlessAreMachines() {
        String chrome = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";
        assertThat(TrafficFilter.machineReason(chrome, false, false)).isNull();
        assertThat(TrafficFilter.machineReason("Googlebot/2.1", false, false)).isEqualTo("bot");
        assertThat(TrafficFilter.machineReason("Mozilla/5.0 HeadlessChrome/120", false, false)).isEqualTo("bot");
        assertThat(TrafficFilter.machineReason("curl/8.0", false, false)).isEqualTo("bot");
        assertThat(TrafficFilter.machineReason(null, false, false)).isEqualTo("bot");
        assertThat(TrafficFilter.machineReason(chrome, true, false)).isEqualTo("bot");
        assertThat(TrafficFilter.machineReason(chrome, false, true)).isEqualTo("prefetch");
    }

    @Test
    void moneyIsProRatedToTheMinute() {
        // 10 days, 100.00 AZN: 4 days still to run -> 60.00 spent, 40.00 left.
        PromotionBudget.Money m = PromotionBudget.compute("ACTIVE", new BigDecimal("100"), 10, 4 * 86400.0);
        assertThat(m.spent()).isEqualByComparingTo("60.00");
        assertThat(m.remaining()).isEqualByComparingTo("40.00");
        assertThat(m.daysLeft()).isEqualTo(4);
        // One minute in: 1/14400 of 100.00 = 0.0069 -> 0.01
        PromotionBudget.Money start = PromotionBudget.compute("ACTIVE", new BigDecimal("100"), 10, 10 * 86400.0 - 60);
        assertThat(start.spent()).isEqualByComparingTo("0.01");
        assertThat(start.daysLeft()).isEqualTo(10);
    }

    @Test
    void pausedFreezesWhatIsLeftAndEndedIsFullySpent() {
        PromotionBudget.Money paused = PromotionBudget.compute("PAUSED", new BigDecimal("70"), 7, 3 * 86400.0 + 30);
        assertThat(paused.remaining().add(paused.spent())).isEqualByComparingTo("70.00");
        assertThat(paused.daysLeft()).isEqualTo(4);
        PromotionBudget.Money ended = PromotionBudget.compute("ENDED", new BigDecimal("70"), 7, 0.0);
        assertThat(ended.spent()).isEqualByComparingTo("70.00");
        assertThat(ended.remaining()).isEqualByComparingTo("0.00");
        PromotionBudget.Money pending = PromotionBudget.compute("PENDING", new BigDecimal("70"), 7, null);
        assertThat(pending.paid()).isEqualByComparingTo("0");
        assertThat(pending.remaining()).isEqualByComparingTo("0");
    }
}
