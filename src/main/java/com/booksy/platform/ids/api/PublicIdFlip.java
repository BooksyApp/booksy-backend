package com.booksy.platform.ids.api;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * UUID phase 2, output side: rewrites the internal numeric ids in a JDBC-shaped response tree
 * (nested {@code Map}/{@code List}) to public UUID strings, at the controller boundary — so the
 * services (and other modules reading the same Maps) keep their long ids.
 *
 * <pre>{@code
 * return PublicIdFlip.flip(publicIds, rows, Map.of(
 *         "id", PublicIdKind.SALE, "clientId", PublicIdKind.CLIENT, "staffIds", PublicIdKind.STAFF));
 * }</pre>
 *
 * Keys are given camelCase; the snake_case spelling ({@code client_id}) matches too. A value may
 * be a number (→ UUID string), a collection of numbers (→ list of UUID strings), or null (kept).
 * One {@link PublicIds#toPublicAll} query per kind. An id with no row becomes null. Maps are
 * replaced by copies (JDBC maps may be shared).
 *
 * <p>With {@link #WELL_KNOWN} (Eng B): {@code flip(ids, rows, PublicIdKind.SALE)} maps {@code id}
 * to the given kind and every well-known reference key (businessId, staffId, serviceId…) by name;
 * {@code extra} adds or overrides keys. The {@code id} kind is always explicit, never defaulted.
 * Records/DTOs: inject {@code platform.ids.web.PublicIdFlipper}, which turns them into a Map tree with the application's
 * own ObjectMapper first (so dates and numbers serialize exactly as before).
 */
public final class PublicIdFlip {

    private PublicIdFlip() {}

    /**
     * Reference keys that mean the same table wherever they appear (camelCase; snake_case and the
     * plural {@code *Ids} list form match too). architecture/IdOfConsistencyTest checks @IdOf
     * parameter names against this same map, so input and output never diverge.
     */
    public static final Map<String, PublicIdKind> WELL_KNOWN = Map.ofEntries(
            Map.entry("businessId", PublicIdKind.BUSINESS),
            Map.entry("studioId", PublicIdKind.BUSINESS),
            Map.entry("salonId", PublicIdKind.BUSINESS),
            Map.entry("staffId", PublicIdKind.STAFF),
            Map.entry("clientId", PublicIdKind.CLIENT),
            Map.entry("serviceId", PublicIdKind.SERVICE),
            Map.entry("userId", PublicIdKind.USER),
            Map.entry("ownerId", PublicIdKind.USER),
            Map.entry("promotionId", PublicIdKind.SALON_PROMOTION),
            Map.entry("cardId", PublicIdKind.LOYALTY_CARD),
            Map.entry("categoryId", PublicIdKind.CATEGORY),
            Map.entry("addonId", PublicIdKind.ADDON),
            Map.entry("reviewId", PublicIdKind.REVIEW),
            Map.entry("appointmentId", PublicIdKind.APPOINTMENT),
            Map.entry("bookingId", PublicIdKind.APPOINTMENT),
            Map.entry("saleId", PublicIdKind.SALE),
            Map.entry("invoiceId", PublicIdKind.INVOICE),
            Map.entry("supplierId", PublicIdKind.SUPPLIER),
            Map.entry("productId", PublicIdKind.PRODUCT),
            Map.entry("roleId", PublicIdKind.BUSINESS_ROLE),
            Map.entry("noteId", PublicIdKind.CLIENT_NOTE),
            Map.entry("campaignId", PublicIdKind.MARKETING_CAMPAIGN),
            Map.entry("orderId", PublicIdKind.PURCHASE_ORDER),
            Map.entry("lineId", PublicIdKind.PAYROLL_LINE),
            Map.entry("runId", PublicIdKind.PAYROLL_RUN),
            Map.entry("advanceId", PublicIdKind.STAFF_ADVANCE),
            Map.entry("batchId", PublicIdKind.PAYOUT_BATCH),
            Map.entry("expenseId", PublicIdKind.EXPENSE),
            Map.entry("blockId", PublicIdKind.RECURRING_BLOCK),
            Map.entry("entryId", PublicIdKind.TIME_ENTRY),
            Map.entry("sessionId", PublicIdKind.CASH_DRAWER_SESSION),
            Map.entry("usageId", PublicIdKind.REFERRAL_USAGE),
            Map.entry("resourceTypeId", PublicIdKind.RESOURCE_TYPE),
            Map.entry("shiftId", PublicIdKind.SHIFT),
            Map.entry("invitationId", PublicIdKind.INVITATION),
            Map.entry("giftCardId", PublicIdKind.GIFT_CARD),
            Map.entry("membershipId", PublicIdKind.MEMBERSHIP),
            Map.entry("packageId", PublicIdKind.SERVICE_PACKAGE),
            Map.entry("promoCodeId", PublicIdKind.PROMO_CODE),
            Map.entry("timeOffId", PublicIdKind.TIME_OFF));

    /** {@code id} is a row of {@code idKind} (null: the level has no id), plus {@link #WELL_KNOWN}. */
    public static <T> T flip(PublicIds ids, T body, PublicIdKind idKind) {
        return flip(ids, body, idKind, Map.of());
    }

    /** As {@link #flip(PublicIds, Object, PublicIdKind)}; {@code extra} adds or overrides keys. */
    public static <T> T flip(PublicIds ids, T body, PublicIdKind idKind, Map<String, PublicIdKind> extra) {
        return flip(ids, body, idKind, extra, Map.of());
    }

    /**
     * As above; {@code nestedIds} gives the {@code id} kind of the objects under a key
     * ({@code "services" -> SERVICE} for {@code {id, services:[{id}]}}). {@code id} is mapped at the
     * root (each element of a root list) and under these keys only; any other nested id stays as is.
     */
    public static <T> T flip(PublicIds ids, T body, PublicIdKind idKind, Map<String, PublicIdKind> extra,
            Map<String, PublicIdKind> nestedIds) {
        Map<String, PublicIdKind> keys = new HashMap<>();
        WELL_KNOWN.forEach((k, v) -> {
            keys.put(k, v);
            keys.put(k + "s", v);   // staffIds, serviceIds…
        });
        keys.remove("id");
        if (idKind != null) keys.put("id", idKind);
        keys.putAll(extra);
        return flipNested(ids, body, keys, nestedIds);
    }

    public static <T> T flip(PublicIds ids, T body, Map<String, PublicIdKind> keys) {
        return flipNested(ids, body, keys, Map.of());
    }

    @SuppressWarnings("unchecked")
    private static <T> T flipNested(PublicIds ids, T body, Map<String, PublicIdKind> keys, Map<String, PublicIdKind> nested) {
        if (body == null || keys.isEmpty()) return body;
        Map<String, PublicIdKind> byKey = new HashMap<>();
        keys.forEach((k, v) -> {
            byKey.put(k, v);
            byKey.put(snake(k), v);
        });
        Map<PublicIdKind, Set<Long>> wanted = new HashMap<>();
        collect(body, byKey, nested, wanted);
        Map<PublicIdKind, Map<Long, UUID>> resolved = new HashMap<>();
        wanted.forEach((kind, set) -> resolved.put(kind, ids.toPublicAll(kind, set)));
        return (T) rewrite(body, byKey, nested, resolved);
    }

    static String snake(String camel) {
        StringBuilder sb = new StringBuilder();
        for (char c : camel.toCharArray()) {
            if (Character.isUpperCase(c)) sb.append('_').append(Character.toLowerCase(c));
            else sb.append(c);
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    /**
     * The keys for the objects under {@code key}. {@code id} is root-only: below the root it is the
     * nested kind when one is given, otherwise it is NOT mapped (a sale's items[].id is a sale item,
     * and resolving it as a sale could return another row's UUID) — it stays numeric for the leak
     * guard to report.
     */
    private static Map<String, PublicIdKind> child(String key, Map<String, PublicIdKind> byKey, Map<String, PublicIdKind> nested) {
        PublicIdKind k = nested.get(key);
        if (k == null && !byKey.containsKey("id")) return byKey;
        Map<String, PublicIdKind> m = new HashMap<>(byKey);
        if (k == null) m.remove("id");
        else m.put("id", k);
        return m;
    }

    private static void collect(Object n, Map<String, PublicIdKind> byKey, Map<String, PublicIdKind> nested,
            Map<PublicIdKind, Set<Long>> out) {
        if (n instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                PublicIdKind kind = byKey.get(String.valueOf(e.getKey()));
                Object v = e.getValue();
                if (kind != null && v instanceof Number num) {
                    out.computeIfAbsent(kind, k -> new HashSet<>()).add(num.longValue());
                } else if (kind != null && v instanceof Collection<?> c && c.stream().allMatch(x -> x == null || x instanceof Number)) {
                    for (Object x : c) if (x != null) out.computeIfAbsent(kind, k -> new HashSet<>()).add(((Number) x).longValue());
                } else {
                    collect(v, child(String.valueOf(e.getKey()), byKey, nested), nested, out);
                }
            }
        } else if (n instanceof Collection<?> c) {
            for (Object x : c) collect(x, byKey, nested, out);
        }
    }

    private static Object rewrite(Object n, Map<String, PublicIdKind> byKey, Map<String, PublicIdKind> nested,
            Map<PublicIdKind, Map<Long, UUID>> res) {
        if (n instanceof Map<?, ?> m) {
            Map<Object, Object> copy = new java.util.LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                PublicIdKind kind = byKey.get(String.valueOf(e.getKey()));
                Object v = e.getValue();
                if (kind != null && v instanceof Number num) {
                    copy.put(e.getKey(), str(res.get(kind).get(num.longValue())));
                } else if (kind != null && v instanceof Collection<?> c && c.stream().allMatch(x -> x == null || x instanceof Number)) {
                    List<Object> l = new ArrayList<>();
                    for (Object x : c) l.add(x == null ? null : str(res.get(kind).get(((Number) x).longValue())));
                    copy.put(e.getKey(), l);
                } else {
                    copy.put(e.getKey(), rewrite(v, child(String.valueOf(e.getKey()), byKey, nested), nested, res));
                }
            }
            return copy;
        }
        if (n instanceof List<?> l) {
            List<Object> out = new ArrayList<>(l.size());
            for (Object x : l) out.add(rewrite(x, byKey, nested, res));
            return out;
        }
        return n;
    }

    private static String str(UUID u) {
        return u == null ? null : u.toString();
    }
}
