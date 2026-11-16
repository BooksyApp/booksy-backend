package com.booksy.growth.controller;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.core.MethodParameter;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import com.booksy.platform.ids.api.IdRef;
import com.booksy.platform.ids.api.PublicIdFlip;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIdNotFoundException;
import com.booksy.platform.ids.api.PublicIds;

/**
 * UUID phase 2, output side for the growth controllers: every response leaves with public UUIDs
 * instead of internal ids ({@link PublicIdFlip}). The reference keys ({@code clientId},
 * {@code serviceId}, ...) are module-wide ({@link #KEYS}); what {@code id} means is declared per
 * handler with {@link Out}, and a nested list whose rows have their own {@code id} with
 * {@link Out#nested()} ({@code "movements=CASH_DRAWER_MOVEMENT"}). A handler without {@link Out}
 * gets the reference keys only. Runs before the leak guard, which reports anything left.
 */
@Order(0)
@ControllerAdvice(basePackages = "com.booksy.growth")
public class GrowthIdsOut implements ResponseBodyAdvice<Object> {

    /** What {@code id} means in this handler's response, plus nested rows with their own id. */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Out {
        /** Empty: this response has no top-level {@code id} of its own. */
        PublicIdKind[] value() default {};

        /** {@code "key=KIND"}: the {@code id} of rows under {@code key} (any depth). */
        String[] nested() default {};
    }

    static final Map<String, PublicIdKind> KEYS = Map.ofEntries(
            Map.entry("businessId", PublicIdKind.BUSINESS),
            Map.entry("clientId", PublicIdKind.CLIENT),
            Map.entry("cardId", PublicIdKind.LOYALTY_CARD),
            Map.entry("membershipId", PublicIdKind.MEMBERSHIP),
            Map.entry("serviceId", PublicIdKind.SERVICE),
            Map.entry("serviceIds", PublicIdKind.SERVICE),
            Map.entry("rewardServiceId", PublicIdKind.SERVICE),
            Map.entry("loyaltyRewardServiceId", PublicIdKind.SERVICE),
            Map.entry("campaignId", PublicIdKind.MARKETING_CAMPAIGN),
            Map.entry("promotionId", PublicIdKind.SALON_PROMOTION),
            Map.entry("packageId", PublicIdKind.SERVICE_PACKAGE),
            Map.entry("referralCodeId", PublicIdKind.REFERRAL_CODE),
            Map.entry("referrerUserId", PublicIdKind.USER),
            Map.entry("referredUserId", PublicIdKind.USER),
            Map.entry("usedByUserId", PublicIdKind.USER),
            Map.entry("userId", PublicIdKind.USER),
            Map.entry("referredClientId", PublicIdKind.CLIENT),
            Map.entry("referredBusinessId", PublicIdKind.BUSINESS),
            Map.entry("ownerClientId", PublicIdKind.CLIENT),
            Map.entry("appointmentId", PublicIdKind.APPOINTMENT),
            Map.entry("bookingId", PublicIdKind.APPOINTMENT),
            Map.entry("saleId", PublicIdKind.SALE),
            Map.entry("giftCardId", PublicIdKind.GIFT_CARD),
            Map.entry("promoCodeId", PublicIdKind.PROMO_CODE),
            Map.entry("clientMembershipId", PublicIdKind.CLIENT_MEMBERSHIP),
            Map.entry("clientPackageId", PublicIdKind.CLIENT_PACKAGE));

    private final PublicIds publicIds;

    public GrowthIdsOut(PublicIds publicIds) {
        this.publicIds = publicIds;
    }

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
            Class<? extends HttpMessageConverter<?>> converterType, ServerHttpRequest request,
            ServerHttpResponse response) {
        if (body == null || contentType == null || !contentType.getSubtype().contains("json")) return body;
        Out out = returnType.getMethodAnnotation(Out.class);
        PublicIdKind idKind = out == null || out.value().length == 0 ? null : out.value()[0];
        return flip(publicIds, prepare(publicIds, body), idKind, out == null ? new String[0] : out.nested());
    }

    static Object flip(PublicIds ids, Object body, PublicIdKind idKind, String[] nested) {
        if (idKind != null && body instanceof Collection<?> c && !c.isEmpty()
                && c.stream().allMatch(x -> x instanceof Number)) {
            List<Long> raw = c.stream().map(x -> ((Number) x).longValue()).toList();
            Map<Long, UUID> m = ids.toPublicAll(idKind, raw);
            List<String> l = new ArrayList<>();
            for (Long x : raw) l.add(m.get(x) == null ? null : m.get(x).toString());
            return l;
        }
        Object b = body;
        for (String spec : nested) {
            String[] kv = spec.split("=", 2);
            b = flipUnder(ids, b, kv[0], PublicIdKind.valueOf(kv[1]));
        }
        Map<String, PublicIdKind> keys = new HashMap<>(KEYS);
        if (idKind != null) keys.put("id", idKind);
        return PublicIdFlip.flip(ids, b, keys);
    }

    /**
     * Body FK input (number or UUID, phase 1/2 dual input) → internal id. Tenant-scoped kinds are
     * resolved inside {@code businessId} when given. Garbage is a 400, an unknown UUID a 404.
     */
    public static Long in(PublicIds ids, PublicIdKind kind, Object raw, Long businessId) {
        if (raw == null || String.valueOf(raw).isBlank()) return null;
        if (raw instanceof Number n) return n.longValue();
        IdRef ref = IdRef.parse(String.valueOf(raw).trim());
        if (ref == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not an id: " + raw);
        }
        if (!ref.isUuid()) return ref.numeric();
        if (kind.tenantScoped() && businessId != null) return ids.resolve(kind, ref.uuid(), businessId);
        return ids.find(kind, ref.uuid()).orElseThrow(() -> new PublicIdNotFoundException(kind, ref.uuid()));
    }

    /** A copy of a Map body with the given FK keys (and {@code *Ids} lists) resolved by {@link #in}. */
    public static Map<String, Object> in(PublicIds ids, Map<String, Object> body, Map<String, PublicIdKind> keys,
            Long businessId) {
        if (body == null) return null;
        Map<String, Object> copy = new LinkedHashMap<>(body);
        keys.forEach((k, kind) -> {
            Object v = copy.get(k);
            if (v instanceof Collection<?> c) {
                List<Long> l = new ArrayList<>();
                for (Object x : c) l.add(in(ids, kind, x, businessId));
                copy.put(k, l);
            } else if (v != null) {
                copy.put(k, in(ids, kind, v, businessId));
            }
        });
        return copy;
    }

    /** Flips the {@code id} (and references) of whatever sits under {@code key}, at any depth. */
    private static Object flipUnder(PublicIds ids, Object n, String key, PublicIdKind kind) {
        if (n instanceof Map<?, ?> m) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (key.equals(String.valueOf(e.getKey()))) {
                    Map<String, PublicIdKind> keys = new HashMap<>(KEYS);
                    keys.put("id", kind);
                    copy.put(e.getKey(), PublicIdFlip.flip(ids, e.getValue(), keys));
                } else {
                    copy.put(e.getKey(), flipUnder(ids, e.getValue(), key, kind));
                }
            }
            return copy;
        }
        if (n instanceof List<?> l) {
            List<Object> out = new ArrayList<>(l.size());
            for (Object x : l) out.add(flipUnder(ids, x, key, kind));
            return out;
        }
        return n;
    }

    /**
     * Referral codes: {@code ownerId} is a users id (UNIVERSAL), a client (CLIENT_REFERRAL) or a
     * salon (BUSINESS_REFERRAL) — flipped by the row's {@code type} before the generic pass.
     */
    @SuppressWarnings("unchecked")
    static Object prepare(PublicIds ids, Object n) {
        if (n instanceof Map<?, ?> m) {
            Map<String, Object> copy = new LinkedHashMap<>();
            m.forEach((k, v) -> copy.put(String.valueOf(k), prepare(ids, v)));
            Object owner = copy.get("ownerId");
            if (owner instanceof Number num && copy.get("type") != null) {
                PublicIdKind kind = switch (String.valueOf(copy.get("type"))) {
                    case "UNIVERSAL" -> PublicIdKind.USER;
                    case "BUSINESS_REFERRAL" -> PublicIdKind.BUSINESS;
                    default -> PublicIdKind.CLIENT;
                };
                UUID u = ids.toPublicAll(kind, List.of(num.longValue())).get(num.longValue());
                copy.put("ownerId", u == null ? null : u.toString());
            }
            return copy;
        }
        if (n instanceof List<?> l) {
            List<Object> out = new ArrayList<>(l.size());
            for (Object x : l) out.add(prepare(ids, x));
            return out;
        }
        return n;
    }
}
