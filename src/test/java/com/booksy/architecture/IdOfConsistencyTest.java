package com.booksy.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * UUID migration guard: an {@code @IdOf} kind must match the parameter it sits on. A
 * business id resolved as a CLIENT public id (or the reverse) binds the wrong row — this
 * happened once when a script annotated the first of two path variables on a line.
 * Also: {@code businessId} is handled by BusinessIdBinderAdvice and must not carry @IdOf
 * of another kind; int/Integer ids must be supported types.
 */
class IdOfConsistencyTest {

    /** Parameter name → the only kind it may carry. Names not listed (e.g. "id") are free. */
    private static final Map<String, PublicIdKind> BY_NAME = Map.ofEntries(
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
            Map.entry("batchId", PublicIdKind.PAYOUT_BATCH),
            Map.entry("expenseId", PublicIdKind.EXPENSE),
            Map.entry("blockId", PublicIdKind.RECURRING_BLOCK),
            Map.entry("entryId", PublicIdKind.TIME_ENTRY),
            Map.entry("sessionId", PublicIdKind.CASH_DRAWER_SESSION),
            Map.entry("usageId", PublicIdKind.REFERRAL_USAGE));

    @Test
    void idOfKindMatchesParameterName() {
        List<String> wrong = new ArrayList<>();
        for (JavaClass jc : new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.booksy")) {
            Class<?> type;
            try {
                type = Class.forName(jc.getName(), false, getClass().getClassLoader());
            } catch (Throwable e) {
                continue;
            }
            if (!type.isAnnotationPresent(RestController.class)) continue;
            for (Method m : type.getDeclaredMethods()) {
                for (Parameter p : m.getParameters()) {
                    IdOf idOf = p.getAnnotation(IdOf.class);
                    if (idOf == null) continue;
                    String name = bindName(p);
                    Class<?> t = p.getType();
                    if (t != Long.class && t != long.class && t != Integer.class && t != int.class) {
                        wrong.add(type.getSimpleName() + "." + m.getName() + "(" + name + "): unsupported type " + t);
                    }
                    PublicIdKind expected = BY_NAME.get(name);
                    if (expected != null && expected != idOf.value()) {
                        wrong.add(type.getSimpleName() + "." + m.getName() + "(" + name + "): @IdOf(" + idOf.value()
                                + "), expected " + expected);
                    }
                }
            }
        }
        assertThat(wrong).as("@IdOf on the wrong parameter").isEmpty();
    }

    private static String bindName(Parameter p) {
        PathVariable pv = p.getAnnotation(PathVariable.class);
        if (pv != null && !pv.value().isEmpty()) return pv.value();
        if (pv != null && !pv.name().isEmpty()) return pv.name();
        RequestParam rp = p.getAnnotation(RequestParam.class);
        if (rp != null && !rp.value().isEmpty()) return rp.value();
        if (rp != null && !rp.name().isEmpty()) return rp.name();
        return p.getName();
    }
}
