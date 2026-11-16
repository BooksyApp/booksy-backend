package com.booksy.business.api;

import java.text.Normalizer;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Public salon references: {@code <name-slug>_<6-digit code>}, e.g. {@code krakow-cuts_482913}.
 * The code (businesses.public_code, V118) identifies the salon; the name part is for people
 * and search engines and is ignored when resolving.
 */
public interface SalonSlugs {

    /** "Kraków Cuts" + "482913" → "krakow-cuts_482913". */
    static String slug(String name, String code) {
        String base = slugify(name);
        return base.isEmpty() ? code : base + "_" + code;
    }

    /**
     * The salon panel's address segment (business.getbooqi.tech/&lt;key&gt;/calendar):
     * "Bakı Saç" + public_id → "baki-sac_3f0c…". Only the UUID identifies the salon; the
     * name part is cosmetic and a stale one is redirected to this canonical form.
     */
    static String panelKey(String name, java.util.UUID publicId) {
        if (publicId == null) return null;
        String base = slugify(name);
        return base.isEmpty() ? publicId.toString() : base + "_" + publicId;
    }

    /** The UUID at the end of a panel key ("name_uuid" or a bare uuid); empty when there is none. */
    static Optional<java.util.UUID> panelPublicId(String key) {
        if (key == null) return Optional.empty();
        String k = key.trim();
        if (k.length() < 36) return Optional.empty();
        String tail = k.substring(k.length() - 36);
        if (k.length() > 36 && k.charAt(k.length() - 37) != '_') return Optional.empty();
        try {
            java.util.UUID id = java.util.UUID.fromString(tail);
            return id.toString().equalsIgnoreCase(tail) ? Optional.of(id) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static String slugify(String name) {
        if (name == null) return "";
        // Letters NFD does not decompose into ASCII + accent.
        String s = name.toLowerCase(Locale.ROOT)
                .replace("ł", "l").replace("ə", "e").replace("ı", "i").replace("ß", "ss")
                .replace("æ", "ae").replace("ø", "o").replace("đ", "d");
        s = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        s = s.replaceAll("[^a-z0-9]+", "-").replaceAll("(^-+|-+$)", "");
        return s.length() > 60 ? s.substring(0, 60).replaceAll("-+$", "") : s;
    }

    /** Salon id for a slug (or, for old links, a bare numeric id). */
    Optional<Long> resolve(String ref);

    Optional<String> slugFor(long businessId);

    Map<Long, String> slugsFor(Collection<Long> businessIds);

    /** The salon panel's URL segment ({@code <slug>_<publicId>}) for links in salon emails. */
    Optional<String> panelKeyFor(long businessId);
}
