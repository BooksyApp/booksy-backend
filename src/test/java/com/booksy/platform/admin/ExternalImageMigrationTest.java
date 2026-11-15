package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.platform.storage.ImageStorage;
import com.booksy.platform.storage.SafeImageFetcher;

/** SEC-25: the one-off move of external salon images into our uploads. */
class ExternalImageMigrationTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ImageStorage images = mock(ImageStorage.class);
    private final SafeImageFetcher fetcher = mock(SafeImageFetcher.class);
    private final PlatformAdminService admin = mock(PlatformAdminService.class);
    private final ExternalImageMigration job = new ExternalImageMigration(jdbc, images, fetcher, admin);

    @Test
    void anExternalCoverIsDownloadedOnceStoredAndRepointedAndAFailureIsLogged() throws Exception {
        when(jdbc.queryForList(contains("cover_image_url AS url"))).thenReturn(List.of(
                Map.of("id", 1L, "url", "https://cdn.example/a.jpg", "owner", 9L),
                Map.of("id", 2L, "url", "https://cdn.example/a.jpg", "owner", 9L),
                Map.of("id", 3L, "url", "http://169.254.169.254/latest", "owner", 9L)));
        when(fetcher.fetch("https://cdn.example/a.jpg")).thenReturn(new byte[] {1});
        when(fetcher.fetch("http://169.254.169.254/latest")).thenThrow(new SafeImageFetcher.Refused("address not allowed"));
        when(images.storeMigrated(eq(9L), eq(ImageStorage.Purpose.BUSINESS_COVER), any()))
                .thenReturn(new ImageStorage.Stored(UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e"),
                        "/api/public/uploads/0f8fad5b-d9cb-469f-a165-70867728950e.jpg", 1200, 600));

        Map<String, Object> out = job.run("admin@x", false);

        assertThat(out.get("moved")).isEqualTo(2);
        assertThat(out.get("failed")).isEqualTo(1);
        verify(fetcher, times(1)).fetch("https://cdn.example/a.jpg");   // the same URL is fetched once
        verify(jdbc, times(2)).update(contains("UPDATE businesses SET cover_image_url = ?"), any(), any(), any());
        verify(admin).audit(eq("admin@x"), eq("image.migrate.failed"), anyString(), eq("3"), contains("address not allowed"));
    }

    @Test
    void aDryRunChangesNothing() throws Exception {
        when(jdbc.queryForList(contains("logo_url AS url"))).thenReturn(List.of(
                Map.of("id", 1L, "url", "https://cdn.example/l.png", "owner", 9L)));
        Map<String, Object> out = job.run("admin@x", true);
        assertThat(out.get("moved")).isEqualTo(0);
        verify(fetcher, never()).fetch(anyString());
        verify(images, never()).storeMigrated(anyLong(), any(), any());
        verify(jdbc, never()).update(anyString(), any(), any(), any());
    }
}
