package com.booksy.business.service;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.geocode.GeocodeService;

/**
 * Which country a salon is in, from where its owner put it — and so which currency every
 * price of it is shown in.
 *
 * <p>Sign-up sent the country as display text ("Poland") that was only ever glued onto the
 * address, so {@code country_code} stayed null and {@code currency} kept V17's 'USD'
 * default: a salon in Kraków priced in złoty showed "$" in the manager app. The pin is the
 * reliable signal, so it is asked first; the typed name is the fallback for when the
 * geocoder is down or no pin was dropped.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BusinessCountryResolver {

    /** Names the geocoder or an owner may use for a supported country, besides its English one. */
    private static final Map<String, String> LOCAL_NAMES = Map.of(
            "polska", "PL",
            "deutschland", "DE",
            "españa", "ES",
            "espana", "ES",
            "azərbaycan", "AZ",
            "azerbaijan", "AZ",
            "uk", "GB",
            "great britain", "GB",
            "england", "GB");

    private final JdbcTemplate jdbc;
    private final GeocodeService geocode;

    public record Country(String code, String currency, String timezone) {}

    /**
     * @return empty when the request carries nothing about location (an edit to the name,
     *     the hours, …); otherwise the supported country it points at.
     * @throws ResponseStatusException 400 when it points at a country booqi does not operate in.
     */
    public Optional<Country> resolve(String countryText, Double latitude, Double longitude) {
        String text = countryText == null ? "" : countryText.trim();
        String code = null;
        String placeName = text;

        if (latitude != null && longitude != null) {
            Map<String, Object> place = reverseQuietly(latitude, longitude);
            if (place.get("address") instanceof Map<?, ?> address) {
                Object cc = address.get("country_code");
                if (cc instanceof String s && !s.isBlank()) code = s.trim().toUpperCase(Locale.ROOT);
                Object name = address.get("country");
                if (name instanceof String s && !s.isBlank()) placeName = s.trim();
            }
        }
        if (code == null && !text.isEmpty()) {
            code = codeFromText(text);
        }
        if (code == null) {
            // A typed country we do not know is a definite "not here". No text and no answer
            // from the geocoder is "cannot tell" — leave the salon as it is rather than refuse.
            if (!text.isEmpty()) throw unsupported(text);
            return Optional.empty();
        }

        String lookup = code;
        Optional<Country> country = jdbc.query(
                "SELECT code, currency, default_timezone FROM supported_countries WHERE code = ? AND active = true",
                rs -> rs.next() ? Optional.of(new Country(rs.getString("code"), rs.getString("currency"),
                                rs.getString("default_timezone")))
                        : Optional.<Country>empty(),
                lookup);
        if (country.isEmpty()) throw unsupported(placeName.isEmpty() ? code : placeName);
        return country;
    }

    private Map<String, Object> reverseQuietly(double lat, double lon) {
        try {
            Map<String, Object> place = geocode.reverse(lat, lon);
            return place == null ? Map.of() : place;
        } catch (ResponseStatusException e) {
            // Geocoder down: fall back to the typed name rather than refuse the sign-up.
            log.warn("Country lookup by pin failed for {},{} — falling back to the typed name", lat, lon);
            return Map.of();
        }
    }

    private String codeFromText(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        String local = LOCAL_NAMES.get(lower);
        if (local != null) return local;
        return jdbc.query(
                "SELECT code FROM supported_countries WHERE lower(name) = ? OR code = ?",
                rs -> rs.next() ? rs.getString(1) : null,
                lower, text.toUpperCase(Locale.ROOT));
    }

    private static ResponseStatusException unsupported(String where) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "booqi is not open in " + where + " yet, so a salon there cannot be set up.");
    }
}
