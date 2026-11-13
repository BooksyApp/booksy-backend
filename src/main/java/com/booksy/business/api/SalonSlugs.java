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
}
