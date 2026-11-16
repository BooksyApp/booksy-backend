package com.booksy.business.service;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.business.api.SalonSlugs;

/**
 * Public salon references: {@code <name-slug>_<6-digit code>}, e.g. {@code krakow-cuts_482913}.
 * The code (businesses.public_code, V118) is what identifies the salon; the name part is
 * there for people and search engines and is ignored when resolving.
 */
@Service
public class SalonSlugsImpl implements SalonSlugs {

    private static final Pattern CODE_AT_END = Pattern.compile("(?:^|_)(\\d{6})$");
    private static final Pattern NUMERIC = Pattern.compile("\\d{1,9}");

    private final JdbcTemplate jdbc;

    public SalonSlugsImpl(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The salon id a public reference points at: a slug ending in its code, or a bare
     * numeric id (old links, kept working so they can be redirected to the slug).
     */
    @Override
    public Optional<Long> resolve(String ref) {
        if (ref == null || ref.isBlank()) return Optional.empty();
        Matcher m = CODE_AT_END.matcher(ref.trim());
        if (m.find()) {
            return jdbc.query("SELECT id FROM businesses WHERE public_code = ?",
                    rs -> rs.next() ? Optional.of(rs.getLong(1)) : Optional.<Long>empty(), m.group(1));
        }
        if (NUMERIC.matcher(ref.trim()).matches()) {
            long id = Long.parseLong(ref.trim());
            return jdbc.query("SELECT id FROM businesses WHERE id = ?",
                    rs -> rs.next() ? Optional.of(rs.getLong(1)) : Optional.<Long>empty(), id);
        }
        return Optional.empty();
    }

    @Override
    public Optional<String> slugFor(long businessId) {
        return Optional.ofNullable(slugsFor(java.util.List.of(businessId)).get(businessId));
    }

    @Override
    public Optional<String> panelKeyFor(long businessId) {
        return jdbc.query("SELECT name, public_id FROM businesses WHERE id = ?",
                rs -> rs.next()
                        ? Optional.ofNullable(SalonSlugs.panelKey(rs.getString(1), rs.getObject(2, java.util.UUID.class)))
                        : Optional.<String>empty(),
                businessId);
    }

    @Override
    public Map<Long, String> slugsFor(Collection<Long> businessIds) {
        Map<Long, String> out = new HashMap<>();
        if (businessIds == null || businessIds.isEmpty()) return out;
        Long[] ids = businessIds.toArray(new Long[0]);
        jdbc.query(con -> {
            var ps = con.prepareStatement("SELECT id, name, public_code FROM businesses WHERE id = ANY(?)");
            ps.setArray(1, con.createArrayOf("bigint", ids));
            return ps;
        }, rs -> {
            out.put(rs.getLong(1), SalonSlugs.slug(rs.getString(2), rs.getString(3)));
        });
        return out;
    }
}
