package com.booksy.platform.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class PricingServiceTest {

    private static final ObjectMapper M = new ObjectMapper();

    private static JsonNode json(String s) throws Exception {
        return M.readTree(s);
    }

    private static final String CFG = """
        {"isFreeDuringLaunch":true,"launchBanner":{"az":"Pulsuz","en":"Free"},
         "plans":[
          {"id":"pro","visibility":"coming_soon","period":"month","name":{"az":"Pro","en":"Pro"},
           "prices":{"AZ":{"amount":29,"currency":"AZN"},"PL":{"amount":79,"currency":"PLN"}},
           "features":{"az":["A","B"]},"badge":{"az":"Tezliklə"}},
          {"id":"secret","visibility":"hidden","name":{"az":"Gizli"}}]}""";

    @Test
    @SuppressWarnings("unchecked")
    void publicViewDropsHiddenPlansAndResolvesCountryAndLocale() throws Exception {
        Map<String, Object> v = PricingService.publicView(json(CFG), "pl", "ru", null);
        List<Map<String, Object>> plans = (List<Map<String, Object>>) v.get("plans");
        assertThat(plans).hasSize(1);
        assertThat(plans.get(0)).containsEntry("id", "pro").containsEntry("currency", "PLN")
                .containsEntry("status", "coming_soon").containsEntry("name", "Pro");
        assertThat(plans.get(0).get("features")).isEqualTo(List.of("A", "B")); // falls back to az
        assertThat(v.get("launchBanner")).isEqualTo("Pulsuz");
        assertThat(v.toString()).doesNotContain("Gizli");
    }

    @Test
    @SuppressWarnings("unchecked")
    void unknownCountryGivesNoPriceNotAWrongOne() throws Exception {
        Map<String, Object> v = PricingService.publicView(json(CFG), "DE", "en", null);
        Map<String, Object> plan = ((List<Map<String, Object>>) v.get("plans")).get(0);
        assertThat(plan.get("price")).isNull();
    }

    @Test
    void validationRejectsBadVisibilityAndDuplicates() throws Exception {
        PricingService.validate(json(CFG));
        assertThatThrownBy(() -> PricingService.validate(json(
                "{\"isFreeDuringLaunch\":true,\"plans\":[{\"id\":\"a\",\"visibility\":\"live\",\"name\":{\"az\":\"x\"}}]}")))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> PricingService.validate(json(
                "{\"isFreeDuringLaunch\":true,\"plans\":[{\"id\":\"a\",\"visibility\":\"hidden\",\"name\":{\"az\":\"x\"}},"
                + "{\"id\":\"a\",\"visibility\":\"hidden\",\"name\":{\"az\":\"x\"}}]}")))
                .isInstanceOf(ResponseStatusException.class);
    }
}
