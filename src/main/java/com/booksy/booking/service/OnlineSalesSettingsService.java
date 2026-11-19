package com.booksy.booking.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * FG-W6-05/06/09: the salon's switches and limits for selling online (gift cards, wallet top-ups).
 * Everything is off until the salon turns it on; the public view is empty while the platform has
 * no Stripe keys, so nothing is offered that could not be paid for.
 */
@Service
public class OnlineSalesSettingsService {

    static final BigDecimal CEILING = new BigDecimal("5000");
    static final int MAX_PRESETS = 6;

    public record Settings(boolean giftCardsEnabled, BigDecimal giftCardMin, BigDecimal giftCardMax,
                           List<BigDecimal> giftCardPresets, boolean walletEnabled,
                           BigDecimal walletMin, BigDecimal walletMax) {}

    public record Update(Boolean giftCardsEnabled, BigDecimal giftCardMin, BigDecimal giftCardMax,
                         List<BigDecimal> giftCardPresets, Boolean walletEnabled,
                         BigDecimal walletMin, BigDecimal walletMax) {}

    private final JdbcTemplate jdbc;
    private final PaymentService payments;

    public OnlineSalesSettingsService(JdbcTemplate jdbc, PaymentService payments) {
        this.jdbc = jdbc;
        this.payments = payments;
    }

    public Settings get(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT gift_cards_enabled, gift_card_min, gift_card_max, gift_card_presets, wallet_enabled, "
                + "wallet_min, wallet_max FROM online_sales_settings WHERE business_id = ?", businessId);
        if (rows.isEmpty()) {
            return new Settings(false, new BigDecimal("10.00"), new BigDecimal("500.00"),
                    parsePresets("25,50,100"), false, new BigDecimal("5.00"), new BigDecimal("500.00"));
        }
        Map<String, Object> r = rows.get(0);
        return new Settings(Boolean.TRUE.equals(r.get("gift_cards_enabled")), money(r.get("gift_card_min")),
                money(r.get("gift_card_max")), parsePresets(String.valueOf(r.get("gift_card_presets"))),
                Boolean.TRUE.equals(r.get("wallet_enabled")), money(r.get("wallet_min")), money(r.get("wallet_max")));
    }

    /** Hub: change any of the settings; a null field is left as it is. */
    public Settings update(long businessId, Update u) {
        Settings cur = get(businessId);
        boolean gift = u.giftCardsEnabled() != null ? u.giftCardsEnabled() : cur.giftCardsEnabled();
        BigDecimal gMin = u.giftCardMin() != null ? money(u.giftCardMin()) : cur.giftCardMin();
        BigDecimal gMax = u.giftCardMax() != null ? money(u.giftCardMax()) : cur.giftCardMax();
        boolean wallet = u.walletEnabled() != null ? u.walletEnabled() : cur.walletEnabled();
        BigDecimal wMin = u.walletMin() != null ? money(u.walletMin()) : cur.walletMin();
        BigDecimal wMax = u.walletMax() != null ? money(u.walletMax()) : cur.walletMax();
        List<BigDecimal> presets = u.giftCardPresets() != null
                ? u.giftCardPresets().stream().map(OnlineSalesSettingsService::money).distinct().sorted().toList()
                : cur.giftCardPresets();
        requireRange(gMin, gMax);
        requireRange(wMin, wMax);
        if (presets.size() > MAX_PRESETS) {
            throw bad("At most " + MAX_PRESETS + " preset amounts");
        }
        for (BigDecimal p : presets) {
            if (p.compareTo(gMin) < 0 || p.compareTo(gMax) > 0) {
                throw bad("Preset " + p + " is outside the minimum and maximum");
            }
        }
        jdbc.update("INSERT INTO online_sales_settings (business_id, gift_cards_enabled, gift_card_min, gift_card_max, "
                + "gift_card_presets, wallet_enabled, wallet_min, wallet_max, updated_at) VALUES (?,?,?,?,?,?,?,?,NOW()) "
                + "ON CONFLICT (business_id) DO UPDATE SET gift_cards_enabled = EXCLUDED.gift_cards_enabled, "
                + "gift_card_min = EXCLUDED.gift_card_min, gift_card_max = EXCLUDED.gift_card_max, "
                + "gift_card_presets = EXCLUDED.gift_card_presets, wallet_enabled = EXCLUDED.wallet_enabled, "
                + "wallet_min = EXCLUDED.wallet_min, wallet_max = EXCLUDED.wallet_max, updated_at = NOW()",
                businessId, gift, gMin, gMax, joinPresets(presets), wallet, wMin, wMax);
        return get(businessId);
    }

    /** Hub: the settings plus whether the platform can take online payments at all. */
    public Map<String, Object> hubView(long businessId) {
        Map<String, Object> out = new LinkedHashMap<>(toMap(get(businessId)));
        out.put("stripeEnabled", payments.isOnlineEnabled());
        out.put("currency", currencyOf(businessId));
        return out;
    }

    public static Map<String, Object> toMap(Settings s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("giftCardsEnabled", s.giftCardsEnabled());
        m.put("giftCardMin", s.giftCardMin());
        m.put("giftCardMax", s.giftCardMax());
        m.put("giftCardPresets", s.giftCardPresets());
        m.put("walletEnabled", s.walletEnabled());
        m.put("walletMin", s.walletMin());
        m.put("walletMax", s.walletMax());
        return m;
    }

    public String currencyOf(long businessId) {
        List<String> c = jdbc.queryForList("SELECT currency FROM businesses WHERE id = ?", String.class, businessId);
        return c.isEmpty() || c.get(0) == null || c.get(0).isBlank() ? "USD" : c.get(0).toUpperCase();
    }

    static BigDecimal money(Object v) {
        BigDecimal b = v instanceof BigDecimal bd ? bd : new BigDecimal(String.valueOf(v));
        return b.setScale(2, RoundingMode.HALF_UP);
    }

    static List<BigDecimal> parsePresets(String csv) {
        List<BigDecimal> out = new ArrayList<>();
        if (csv == null || csv.isBlank()) return out;
        for (String part : csv.split(",")) {
            try {
                if (!part.isBlank()) out.add(money(new BigDecimal(part.trim())));
            } catch (NumberFormatException ignored) { /* a bad stored value is skipped, never shown */ }
        }
        return out;
    }

    private static String joinPresets(List<BigDecimal> presets) {
        return String.join(",", presets.stream().map(p -> p.stripTrailingZeros().toPlainString()).toList());
    }

    private static void requireRange(BigDecimal min, BigDecimal max) {
        if (min.signum() <= 0 || max.compareTo(min) < 0 || max.compareTo(CEILING) > 0) {
            throw bad("The minimum must be above zero and the maximum between the minimum and " + CEILING);
        }
    }

    private static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }
}
