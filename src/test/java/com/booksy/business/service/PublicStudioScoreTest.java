package com.booksy.business.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class PublicStudioScoreTest {

    @Test
    void bayesianScorePullsSmallSamplesTowardTheMean() {
        double one = PublicStudioService.bayesian(5.0, 1, 4.0);     // (40+5)/11
        double many = PublicStudioService.bayesian(4.8, 200, 4.0);  // (40+960)/210
        assertThat(one).isCloseTo(4.091, within(0.001));
        assertThat(many).isGreaterThan(one);
    }

    @Test
    void matchedServicePrefersExactThenWholeWordThenShortest() {
        List<Map<String, Object>> svcs = List.of(
                Map.of("name", "Manicure deluxe spa", "price", 90d, "duration", 60),
                Map.of("name", "Gel manicure", "price", 70d, "duration", 45),
                Map.of("name", "Manicure", "price", 50d, "duration", 30, "active_discount", 20d),
                Map.of("name", "Pedicure", "price", 60d, "duration", 40));
        var m = PublicStudioService.bestMatch(svcs, "manicure");
        assertThat(m.name()).isEqualTo("Manicure");
        assertThat(m.price()).isEqualTo(40d);
        assertThat(m.durationMinutes()).isEqualTo(30);
        assertThat(PublicStudioService.bestMatch(svcs, "massage")).isNull();
        assertThat(PublicStudioService.bestMatch(svcs, " ")).isNull();
    }
}
