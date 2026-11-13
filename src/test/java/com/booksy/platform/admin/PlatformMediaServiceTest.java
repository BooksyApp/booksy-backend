package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.storage.ImageStorage;

class PlatformMediaServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ImageStorage images = mock(ImageStorage.class);
    private final PlatformAdminService admin = mock(PlatformAdminService.class);
    private final PlatformMediaService media = new PlatformMediaService(jdbc, images, admin);

    @Test
    void removingAPhotoTakesItOffEveryPageAndIsAudited() {
        UUID id = UUID.randomUUID();
        String url = ImageStorage.urlOf(id);
        when(images.delete(id)).thenReturn(true);

        media.remove("admin@x.test", id, "nudity");

        verify(jdbc).update("UPDATE staff SET avatar_url = NULL WHERE avatar_url = ?", url);
        verify(jdbc).update("UPDATE businesses SET cover_image_url = NULL WHERE cover_image_url = ?", url);
        verify(jdbc).update("UPDATE businesses SET logo_url = NULL WHERE logo_url = ?", url);
        verify(images).delete(id);
        verify(admin).audit("admin@x.test", "upload.remove", "upload", id.toString(), "nudity");
    }

    @Test
    void anUnknownPhotoIsA404AndNothingIsAudited() {
        UUID id = UUID.randomUUID();
        when(images.delete(id)).thenReturn(false);

        assertThatThrownBy(() -> media.remove("admin@x.test", id, "x"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404");
        verify(admin, never()).audit(anyString(), anyString(), anyString(), anyString(), anyString());
    }
}
