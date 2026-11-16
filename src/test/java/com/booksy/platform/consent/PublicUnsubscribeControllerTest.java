package com.booksy.platform.consent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class PublicUnsubscribeControllerTest {

    private final UnsubscribeLinks links = new UnsubscribeLinks("test-secret", "https://x.test");
    private final ConsentLogService log = mock(ConsentLogService.class);
    private final PublicUnsubscribeController controller = new PublicUnsubscribeController(links, log);

    @Test
    void validTokenWritesAnOptOut() {
        String token = links.token("Aysel@X.test", "marketing_email");
        assertThat(controller.unsubscribe(Map.of("token", token))).containsEntry("unsubscribed", true);
        verify(log).record(null, "aysel@x.test", null, "marketing_email", false, null, "unsubscribe_link");
    }

    @Test
    void forgedTokenIs400AndWritesNothing() {
        String good = links.token("a@x.test", "marketing_email");
        String forged = new UnsubscribeLinks("other-secret", "").token("a@x.test", "marketing_email");
        String swapped = links.token("b@x.test", "marketing_email").split("\\.")[0] + "." + good.split("\\.")[1];
        for (String bad : new String[] {forged, swapped, "garbage", "a.b", "", null}) {
            Map<String, String> body = new java.util.HashMap<>();
            body.put("token", bad);
            assertThatThrownBy(() -> controller.unsubscribe(body))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        }
        verifyNoInteractions(log);
    }

    @Test
    void urlPointsAtTheSitePage() {
        assertThat(links.url("a@x.test", "owner_tips")).startsWith("https://x.test/unsubscribe?t=");
    }
}
