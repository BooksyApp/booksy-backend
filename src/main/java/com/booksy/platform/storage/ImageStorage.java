package com.booksy.platform.storage;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Images people upload (review photos, staff avatars, salon cover/logo/gallery), kept on the
 * server's disk under {@code app.uploads.dir} — a Docker volume in production.
 *
 * Every image is decoded and re-encoded as a JPEG, never stored as sent: that drops EXIF
 * (phone photos carry the GPS position of the customer's home), refuses anything that is not
 * really an image whatever its name says, and caps the size. Files are named by a random
 * UUID, so one upload's address says nothing about any other.
 */
@Slf4j
@Service
public class ImageStorage {

    public enum Purpose {
        REVIEW(1600, 400, 400, 0, 0, "A review photo must be at least 400 × 400 px."),
        STAFF_AVATAR(512, 256, 256, 0.8, 1.25, "The profile photo must be at least 256 × 256 px and roughly square."),
        BUSINESS_LOGO(512, 256, 256, 0.8, 1.25, "The logo must be at least 256 × 256 px and roughly square."),
        BUSINESS_COVER(2000, 1200, 500, 1.6, 3.2, "The cover photo must be at least 1200 × 500 px and landscape."),
        BUSINESS_PHOTO(2000, 800, 600, 0, 0, "A gallery photo must be at least 800 × 600 px."),
        /** FG-W2-29: a specialist's work, on their public "Works" gallery. */
        STAFF_PORTFOLIO(1600, 400, 400, 0, 0, "A portfolio photo must be at least 400 × 400 px."),
        /** A salon's finished work for the public Looks feed. */
        LOOK(1600, 600, 600, 0, 0, "A look photo must be at least 600 × 600 px."),
        /** A customer's own profile photo. */
        AVATAR(512, 128, 128, 0.5, 2.0, "The profile photo must be at least 128 × 128 px."),
        CLIENT_PHOTO(1600, 0, 0, 0, 0, "");

        final int maxSide;
        final int minWidth;
        final int minHeight;
        /** Allowed width / height range; 0 means no limit. */
        final double minAspect;
        final double maxAspect;
        final String requirement;

        Purpose(int maxSide, int minWidth, int minHeight, double minAspect, double maxAspect, String requirement) {
            this.maxSide = maxSide;
            this.minWidth = minWidth;
            this.minHeight = minHeight;
            this.minAspect = minAspect;
            this.maxAspect = maxAspect;
            this.requirement = requirement;
        }

        boolean accepts(int w, int h) {
            if (w < minWidth || h < minHeight) return false;
            double aspect = (double) w / h;
            return (minAspect == 0 || aspect >= minAspect) && (maxAspect == 0 || aspect <= maxAspect);
        }
    }

    public record Stored(UUID id, String url, int width, int height) {}

    static final long MAX_BYTES = 8L * 1024 * 1024;
    static final long MAX_PIXELS = 50_000_000L;

    /** Width and height from the image header, without decoding pixels; null if unreadable. */
    static long[] declaredSize(byte[] data) {
        try (javax.imageio.stream.ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            if (in == null) return null;
            java.util.Iterator<javax.imageio.ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) return null;
            javax.imageio.ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                return new long[] {reader.getWidth(0), reader.getHeight(0)};
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
    static final int MAX_PER_USER_PER_DAY = 200;
    public static final String URL_PREFIX = "/api/public/uploads/";

    private final JdbcTemplate jdbc;
    private final Path root;

    public ImageStorage(JdbcTemplate jdbc, @Value("${app.uploads.dir:./uploads}") String dir) {
        this.jdbc = jdbc;
        this.root = Paths.get(dir).toAbsolutePath().normalize();
    }

    /** Folder for non-image media (story videos), next to the photos. */
    public Path mediaDir(String sub) {
        return root.resolve(sub).normalize();
    }

    public Stored store(long ownerUserId, Purpose purpose, byte[] data) {
        return store(ownerUserId, purpose, data, true);
    }

    /**
     * SEC-25 migration: an old external photo is re-encoded like any upload but kept even
     * when it is below today's minimum size for its slot — refusing it would only blank a
     * salon's cover. Everything else (type, size, pixel cap, re-encode) is the same.
     */
    public Stored storeMigrated(long ownerUserId, Purpose purpose, byte[] data) {
        return store(ownerUserId, purpose, data, false);
    }

    private static final java.util.regex.Pattern UPLOAD_URL = java.util.regex.Pattern.compile(
            "^(?:https?://[^/\\s]+)?(/api/public/uploads/[0-9a-fA-F-]{36}\\.jpg)$");

    /**
     * SEC-25: a salon image (cover, logo, staff avatar, service image) must be one of our
     * uploads. Null = unchanged and "" = cleared pass through; an absolute link to an
     * upload is stored relative; anything else is a 400.
     */
    public static String requireUploadUrl(String url) {
        if (url == null || url.isBlank()) return url;
        java.util.regex.Matcher m = UPLOAD_URL.matcher(url.trim());
        if (!m.matches()) throw bad("Upload the image instead of linking to it.");
        return m.group(1);
    }

    private Stored store(long ownerUserId, Purpose purpose, byte[] data, boolean enforcePurpose) {
        if (data == null || data.length == 0) throw bad("The file is empty.");
        if (data.length > MAX_BYTES) throw bad("The image is larger than 8 MB.");
        if (!looksLikeJpegOrPng(data)) throw bad("Only JPEG and PNG images can be uploaded.");
        Integer today = jdbc.queryForObject(
                "SELECT COUNT(*) FROM uploads WHERE owner_user_id = ? AND created_at > NOW() - INTERVAL '1 day'",
                Integer.class, ownerUserId);
        if (today != null && today >= MAX_PER_USER_PER_DAY) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many uploads today. Try again tomorrow.");
        }

        // SEC-14: read the header dimensions before decoding. ImageIO.read allocates the
        // full pixel buffer first, so an 8 MB PNG declaring 60000x60000 pixels used to be
        // an out-of-memory on the API before the pixel-count check below ever ran.
        long[] dims = declaredSize(data);
        if (dims == null) throw bad("That file could not be read as an image.");
        if (dims[0] * dims[1] > MAX_PIXELS) throw bad("The image is too large.");

        BufferedImage src;
        try {
            src = ImageIO.read(new ByteArrayInputStream(data));
        } catch (IOException e) {
            src = null;
        }
        if (src == null) throw bad("That file could not be read as an image.");
        if ((long) src.getWidth() * src.getHeight() > MAX_PIXELS) throw bad("The image is too large.");

        if (enforcePurpose && !purpose.accepts(src.getWidth(), src.getHeight())) throw bad(purpose.requirement);

        BufferedImage out = scaled(src, purpose.maxSide);
        UUID id = UUID.randomUUID();
        LocalDate d = LocalDate.now();
        String rel = String.format("%d/%02d/%s.jpg", d.getYear(), d.getMonthValue(), id);
        Path file = root.resolve(rel).normalize();
        try {
            Files.createDirectories(file.getParent());
            try (OutputStream os = Files.newOutputStream(file)) {
                writeJpeg(out, os);
            }
            jdbc.update("INSERT INTO uploads (id, owner_user_id, purpose, path, bytes, width, height) VALUES (?,?,?,?,?,?,?)",
                    id, ownerUserId, purpose.name(), rel, (int) Files.size(file), out.getWidth(), out.getHeight());
        } catch (IOException e) {
            log.error("Could not store upload {}: {}", rel, e.getMessage());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "The image could not be saved.");
        }
        return new Stored(id, urlOf(id), out.getWidth(), out.getHeight());
    }

    /** W1-09: an upload that is personal data and is never served by its bare URL. */
    public boolean isPrivate(String name) {
        UUID id = idFromName(name);
        if (id == null) return false;
        List<String> p = jdbc.queryForList("SELECT purpose FROM uploads WHERE id = ?", String.class, id);
        return !p.isEmpty() && Purpose.CLIENT_PHOTO.name().equals(p.get(0));
    }

    /** The upload behind one of our URLs (signed or not), or null for anything else. */
    public static UUID uploadIdOf(String url) {
        if (url == null || !url.startsWith(URL_PREFIX)) return null;
        String u = url;
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        return idFromRef(u);
    }

    /** Widths a public photo may be requested at (?w=), so a card does not download the 2000 px original. */
    public static final java.util.Set<Integer> VARIANT_WIDTHS = java.util.Set.of(320, 480, 640, 800, 900, 1200, 1600, 1800);

    /**
     * A width variant of a public photo, made on first request and kept next to the originals.
     * Falls back to the original when the image is not wider than {@code w}.
     */
    public Optional<Path> variantFor(String name, int w) {
        Optional<Path> orig = fileFor(name);
        if (orig.isEmpty() || !VARIANT_WIDTHS.contains(w)) return orig;
        UUID id = idFromName(name);
        Path dir = root.resolve("variants").normalize();
        Path out = dir.resolve(id + "_" + w + ".jpg");
        try {
            if (Files.isRegularFile(out)) return Optional.of(out);
            BufferedImage src = ImageIO.read(orig.get().toFile());
            if (src == null || src.getWidth() <= w) return orig;
            BufferedImage small = scaled(src, w);
            if (src.getHeight() > src.getWidth()) small = scaled(src, (int) Math.round(w * (double) src.getHeight() / src.getWidth()));
            Files.createDirectories(dir);
            Path tmp = dir.resolve(id + "_" + w + "." + UUID.randomUUID() + ".tmp");
            try (OutputStream os = Files.newOutputStream(tmp)) {
                writeJpeg(small, os);
            }
            Files.move(tmp, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return Optional.of(out);
        } catch (IOException | RuntimeException e) {
            return orig;
        }
    }

    /** The file behind a public name ("<uuid>.jpg"), if it exists. */
    public Optional<Path> fileFor(String name) {
        UUID id = idFromName(name);
        if (id == null) return Optional.empty();
        List<String> rel = jdbc.queryForList("SELECT path FROM uploads WHERE id = ?", String.class, id);
        if (rel.isEmpty()) return Optional.empty();
        Path file = root.resolve(rel.get(0)).normalize();
        return file.startsWith(root) && Files.isRegularFile(file) ? Optional.of(file) : Optional.empty();
    }

    /**
     * The upload ids in {@code refs} (ids or our own URLs), checked: each must exist, belong
     * to {@code ownerUserId} and have been uploaded for {@code purpose}. 422 otherwise.
     */
    public List<UUID> requireOwned(long ownerUserId, Purpose purpose, Collection<String> refs) {
        if (refs == null || refs.isEmpty()) return List.of();
        List<UUID> ids = refs.stream().map(ImageStorage::idFromRef).toList();
        for (UUID id : ids) {
            Map<String, Object> row = id == null ? null : jdbc.query(
                    "SELECT owner_user_id, purpose FROM uploads WHERE id = ?",
                    rs -> rs.next() ? Map.<String, Object>of("o", rs.getLong(1), "p", rs.getString(2)) : null, id);
            if (row == null || ((Long) row.get("o")) != ownerUserId || !purpose.name().equals(row.get("p"))) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "One of the photos is not yours or no longer exists.");
            }
        }
        return ids.stream().distinct().toList();
    }

    /**
     * Remove an upload for good: the file and its row (review_photos / business_photos go
     * with it through their foreign keys). Returns false when there was nothing to remove.
     */
    public boolean delete(UUID id) {
        List<String> rel = jdbc.queryForList("SELECT path FROM uploads WHERE id = ?", String.class, id);
        if (rel.isEmpty()) return false;
        jdbc.update("DELETE FROM uploads WHERE id = ?", id);
        Path file = root.resolve(rel.get(0)).normalize();
        if (file.startsWith(root)) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                log.warn("Upload {} removed from the database but its file stayed: {}", id, e.getMessage());
            }
        }
        return true;
    }

    public static String urlOf(UUID id) {
        return URL_PREFIX + id + ".jpg";
    }

    static UUID idFromRef(String ref) {
        if (ref == null) return null;
        String s = ref.trim();
        int at = s.lastIndexOf('/');
        return idFromName(at >= 0 ? s.substring(at + 1) : s);
    }

    static UUID idFromName(String name) {
        if (name == null) return null;
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".jpg")) n = n.substring(0, n.length() - 4);
        try {
            return UUID.fromString(n);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static boolean looksLikeJpegOrPng(byte[] b) {
        boolean jpeg = b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF;
        boolean png = b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G';
        return jpeg || png;
    }

    private static BufferedImage scaled(BufferedImage src, int maxSide) {
        int w = src.getWidth(), h = src.getHeight();
        double k = Math.min(1.0, (double) maxSide / Math.max(w, h));
        int nw = Math.max(1, (int) Math.round(w * k)), nh = Math.max(1, (int) Math.round(h * k));
        // Always redraw onto a plain RGB canvas: this is what drops metadata and flattens PNG
        // transparency onto white (JPEG has no alpha).
        BufferedImage out = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, nw, nh);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(src, 0, 0, nw, nh, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static void writeJpeg(BufferedImage img, OutputStream os) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam p = writer.getDefaultWriteParam();
        p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        p.setCompressionQuality(0.85f);
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(os)) {
            writer.setOutput(ios);
            writer.write(null, new IIOImage(img, null, null), p);
        } finally {
            writer.dispose();
        }
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}
