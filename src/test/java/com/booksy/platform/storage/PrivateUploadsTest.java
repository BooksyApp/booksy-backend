package com.booksy.platform.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** W1-09: client photos are served only with a fresh signature made by the salon's own API. */
class PrivateUploadsTest {

    private static final String NAME = "3f1c2a7e-9b4d-4c11-8e2f-5a6b7c8d9e01.jpg";
    private final Instant now = Instant.parse("2026-11-17T10:00:00Z");
    private final PrivateUploads signer = new PrivateUploads("k", Clock.fixed(now, ZoneOffset.UTC));

    private static String q(String url, String key) {
        for (String part : url.substring(url.indexOf('?') + 1).split("&")) {
            if (part.startsWith(key + "=")) return part.substring(key.length() + 1);
        }
        return null;
    }

    @Test
    void signedLinkIsValidUntilItExpiresAndOnlyForItsFile() {
        String url = signer.sign(ImageStorage.URL_PREFIX + NAME);
        long exp = Long.parseLong(q(url, "exp"));
        String sig = q(url, "sig");
        assertThat(url).startsWith(ImageStorage.URL_PREFIX + NAME + "?exp=");
        assertThat(signer.valid(NAME, exp, sig)).isTrue();
        assertThat(signer.valid(NAME, exp + 1, sig)).isFalse();                   // tampered expiry
        assertThat(signer.valid("0" + NAME.substring(1), exp, sig)).isFalse();     // another file
        assertThat(signer.valid(NAME, null, null)).isFalse();                      // bare URL
        PrivateUploads later = new PrivateUploads("k", Clock.fixed(now.plus(PrivateUploads.TTL).plusSeconds(1), ZoneOffset.UTC));
        assertThat(later.valid(NAME, exp, sig)).isFalse();                         // expired
        assertThat(new PrivateUploads("other", Clock.fixed(now, ZoneOffset.UTC)).valid(NAME, exp, sig)).isFalse();
        assertThat(signer.sign("https://elsewhere/x.jpg")).isEqualTo("https://elsewhere/x.jpg");
    }

    @Test
    void theBareUrlOfAClientPhotoIsNotServed() {
        ImageStorage storage = mock(ImageStorage.class);
        when(storage.isPrivate(anyString())).thenReturn(true);
        when(storage.fileFor(anyString())).thenReturn(Optional.empty());
        UploadController ctl = new UploadController(storage, mock(JdbcTemplate.class), signer);
        assertThatThrownBy(() -> ctl.serve(NAME, null, null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }
}
