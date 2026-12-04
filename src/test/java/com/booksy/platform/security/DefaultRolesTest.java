package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

/** ROLES-2026-12-04 (V446): the three seeded roles and what each may and may not hold. */
class DefaultRolesTest {

    private static final List<String> ADMIN_ONLY = List.of("client.edit", "client.delete", "client.erase", "client.import",
            "client.export", "client.fields", "business.audit_log");

    /** Keys the Administrator must not hold: the owner's. */
    private static final List<String> OWNER_ONLY_EXACT = List.of("sale.refund", "sale.void", "tip.manage", "wallet.view",
            "tax.view", "pnl.view", "report.revenue", "report.revenue_plan", "report.team", "report.services", "report.clients",
            "report.custom", "staff.create", "staff.edit", "staff.deactivate", "staff.targets", "role.assign", "role.edit",
            "service.delete", "service.price", "business.profile", "business.hours", "business.online_booking",
            "business.notifications", "business.online_sales", "business.consent_forms", "business.google_review",
            "business.staff_assignment", "campaign.create", "campaign.send", "automation.manage", "promo.manage",
            "referral.manage", "addon.manage", "combo.manage", "category.manage", "resource.manage", "product.create",
            "product.edit", "product.delete", "stock.adjust", "stock.count", "stock.transfer", "stock.locations",
            "deposit.forfeit", "look.settings", "calendar.sync_all", "booking.import");
    private static final List<String> OWNER_ONLY_PREFIXES = List.of("payroll.", "commission.", "finance.", "expense.",
            "payout.", "invoice.", "supplier.", "purchase_order.", "chair_rent.", "owner.");

    /** Keys the Administrator has and the Specialist must not. */
    private static final List<String> ADMIN_ONLY_VS_SPECIALIST = List.of("calendar.view_all", "booking.manage_all",
            "sale.view", "client.balance", "client.block", "client.invite", "giftcard.sell", "payment_link.create",
            "staff.invite", "staff.schedule", "rota.manage", "role.edit", "role.assign", "service.create", "service.edit");
    private static final List<String> SPECIALIST_PREFIXES = List.of("cash_drawer.", "report.", "finance.", "staff.create",
            "staff.edit", "staff.deactivate");

    private static Set<String> role(String key) {
        return RolePresets.PRESETS.get(key);
    }

    @Test
    void everyKeyIsInTheCatalogue() {
        for (String r : List.of("MANAGER", "SPECIALIST")) {
            for (String k : role(r)) assertThat(TeamPermission.ofKey(k)).as(r + " " + k).isNotNull();
        }
    }

    @Test
    void noSeededSetHoldsAnAdminOnlyOrOwnerOnlyKey() {
        for (String r : List.of("MANAGER", "SPECIALIST")) {
            assertThat(role(r)).as(r).doesNotContainAnyElementsOf(ADMIN_ONLY);
            for (String k : role(r)) assertThat(TeamPermission.ofKey(k).ungrantable()).as(r + " " + k).isFalse();
        }
        assertThat(RolePresets.everything()).doesNotContainAnyElementsOf(ADMIN_ONLY);
    }

    @Test
    void administratorHasNoneOfTheOwnerOnlyList() {
        Set<String> admin = role("MANAGER");
        assertThat(admin).doesNotContainAnyElementsOf(OWNER_ONLY_EXACT);
        for (String p : OWNER_ONLY_PREFIXES) assertThat(admin).as(p).noneMatch(k -> k.startsWith(p));
        assertThat(admin).contains("calendar.view_all", "booking.manage_all", "sale.create", "cash_drawer.history",
                "client.block", "staff.invite", "timeoff.approve", "service.create");
    }

    @Test
    void specialistHasNoneOfTheAdministratorOnlyList() {
        Set<String> spec = role("SPECIALIST");
        assertThat(spec).doesNotContainAnyElementsOf(ADMIN_ONLY_VS_SPECIALIST);
        for (String p : SPECIALIST_PREFIXES) assertThat(spec).as(p).noneMatch(k -> k.startsWith(p));
        assertThat(role("MANAGER")).containsAll(spec.stream()
                .filter(k -> !Set.of("portfolio.manage", "look.create", "look.edit", "commission.view", "tip.view").contains(k))
                .toList());
        assertThat(spec).contains("calendar.view_own", "commission.view", "tip.view", "portfolio.manage");
    }

    @Test
    void printCounts() {
        assertThat(new TreeSet<>(role("MANAGER"))).hasSize(75);
        assertThat(new TreeSet<>(role("SPECIALIST"))).hasSize(37);
    }
}
