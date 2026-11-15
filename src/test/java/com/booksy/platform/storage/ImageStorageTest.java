package com.booksy.platform.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.web.server.ResponseStatusException;

class ImageStorageTest {

    @TempDir
    Path dir;

    private JdbcTemplate jdbc;
    private ImageStorage storage;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(contains("COUNT(*) FROM uploads"), eq(Integer.class), any())).thenReturn(0);
        storage = new ImageStorage(jdbc, dir.toString());
    }

    private static byte[] png(int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    @Test
    void aPngIsStoredAsAJpegScaledToThePurposeLimit() throws Exception {
        ImageStorage.Stored s = storage.store(7L, ImageStorage.Purpose.STAFF_AVATAR, png(1000, 1000));

        assertThat(s.width()).isEqualTo(512);
        assertThat(s.height()).isEqualTo(512);
        assertThat(s.url()).isEqualTo("/api/public/uploads/" + s.id() + ".jpg");
        try (var files = Files.walk(dir)) {
            Path jpg = files.filter(p -> p.toString().endsWith(".jpg")).findFirst().orElseThrow();
            byte[] head = Files.readAllBytes(jpg);
            assertThat(head[0] & 0xFF).isEqualTo(0xFF);
            assertThat(head[1] & 0xFF).isEqualTo(0xD8);
        }
    }

    @Test
    void imagesTooSmallOrTheWrongShapeForTheirPurposeAreRefused() {
        assertRefused(ImageStorage.Purpose.BUSINESS_COVER, 1000, 500, "at least 1200 × 500 px and landscape");
        assertRefused(ImageStorage.Purpose.BUSINESS_COVER, 1200, 1200, "landscape");
        assertRefused(ImageStorage.Purpose.BUSINESS_COVER, 2400, 500, "landscape");
        assertRefused(ImageStorage.Purpose.BUSINESS_PHOTO, 700, 700, "800 × 600");
        assertRefused(ImageStorage.Purpose.STAFF_AVATAR, 200, 200, "256 × 256");
        assertRefused(ImageStorage.Purpose.STAFF_AVATAR, 2000, 1000, "roughly square");
        assertRefused(ImageStorage.Purpose.BUSINESS_LOGO, 600, 300, "roughly square");
        assertRefused(ImageStorage.Purpose.REVIEW, 300, 500, "400 × 400");
    }

    @Test
    void imagesThatMeetTheRequirementAreAccepted() throws Exception {
        storage.store(7L, ImageStorage.Purpose.BUSINESS_COVER, png(1920, 800));
        storage.store(7L, ImageStorage.Purpose.BUSINESS_PHOTO, png(800, 600));
        storage.store(7L, ImageStorage.Purpose.BUSINESS_LOGO, png(300, 360));
        storage.store(7L, ImageStorage.Purpose.REVIEW, png(400, 900));
    }

    private void assertRefused(ImageStorage.Purpose purpose, int w, int h, String message) {
        assertThatThrownBy(() -> storage.store(7L, purpose, png(w, h)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(message);
    }

    @Test
    void somethingThatIsNotAnImageIsRefusedWhateverItIsCalled() {
        byte[] html = "<html><script>alert(1)</script></html>".getBytes();
        assertThatThrownBy(() -> storage.store(7L, ImageStorage.Purpose.REVIEW, html))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("JPEG and PNG");
    }

    @Test
    void anotherPersonsUploadCannotBeAttached() {
        UUID id = UUID.randomUUID();
        when(jdbc.query(contains("FROM uploads WHERE id"), any(ResultSetExtractor.class), eq(id)))
                .thenReturn(Map.of("o", 99L, "p", "REVIEW"));

        assertThatThrownBy(() -> storage.requireOwned(7L, ImageStorage.Purpose.REVIEW, List.of(ImageStorage.urlOf(id))))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("not yours");
    }

    @Test
    void aFileNameThatIsNotAnUploadIdNeverReachesTheDisk() {
        assertThat(storage.fileFor("../../etc/passwd")).isEmpty();
        assertThat(storage.fileFor("x.jpg")).isEmpty();
    }

    /** A PNG that is only a header claiming {@code w}x{@code h} pixels (no image data). */
    private static byte[] pngHeaderOnly(int w, int h) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        java.nio.ByteBuffer ihdr = java.nio.ByteBuffer.allocate(13).putInt(w).putInt(h)
                .put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0);
        writeChunk(out, "IHDR", ihdr.array());
        writeChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static void writeChunk(java.io.ByteArrayOutputStream out, String type, byte[] data) throws Exception {
        out.write(java.nio.ByteBuffer.allocate(4).putInt(data.length).array());
        byte[] t = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        out.write(t);
        out.write(data);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(t);
        crc.update(data);
        out.write(java.nio.ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
    }

    @Test
    void sec14_aDecompressionBombIsRefusedFromItsHeaderBeforeDecoding() throws Exception {
        byte[] bomb = pngHeaderOnly(60_000, 60_000);
        assertThat(ImageStorage.declaredSize(bomb)).containsExactly(60_000L, 60_000L);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> storage.store(1L, ImageStorage.Purpose.values()[0], bomb))
                .hasMessageContaining("too large");
    }
}
