package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.BookingConflict;
import com.booksy.booking.service.BookingOverridePolicy.Outcome;
import com.booksy.booking.service.BookingOverridePolicy.OverrideRequest;

/** Salon-side booking override: who may force a conflicting booking, and never the customer path. */
class BookingOverridePolicyTest {

    private final BookingOverridePolicy policy = new BookingOverridePolicy();
    private final List<BookingConflict> closed = List.of(BookingConflict.of("CLOSED_DAY", "The business is closed on SUNDAY"));

    @Test
    void noConflictsIsClean() {
        assertThat(policy.decide(List.of(), null, false)).isEqualTo(Outcome.CLEAN);
    }

    @Test
    void conflictsWithoutConfirmReturnTheListAndWhetherTheCallerMayOverride() {
        assertThatThrownBy(() -> policy.decide(closed, null, true))
                .isInstanceOfSatisfying(BookingConflictException.class, e -> {
                    assertThat(e.canOverride()).isTrue();
                    assertThat(e.conflicts()).hasSize(1);
                    assertThat(e.getStatusCode().value()).isEqualTo(409);
                });
        assertThatThrownBy(() -> policy.decide(closed, new OverrideRequest(false, null), false))
                .isInstanceOfSatisfying(BookingConflictException.class, e -> assertThat(e.canOverride()).isFalse());
    }

    @Test
    void confirmedOverrideWithPermissionIsAllowed() {
        assertThat(policy.decide(closed, new OverrideRequest(true, "VIP client"), true)).isEqualTo(Outcome.OVERRIDDEN);
    }

    @Test
    void confirmedOverrideWithoutPermissionIsForbidden() {
        assertThatThrownBy(() -> policy.decide(closed, new OverrideRequest(true, null), false))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(403))
                .isNotInstanceOf(BookingConflictException.class);
    }

    @Test
    void reasonIsTrimmedAndCapped() {
        assertThat(BookingOverridePolicy.cleanReason(new OverrideRequest(true, "  "))).isNull();
        assertThat(BookingOverridePolicy.cleanReason(new OverrideRequest(true, " x ".repeat(400)))).hasSizeLessThanOrEqualTo(500);
    }

    @Test
    void customerPathNeverTouchesOverride() {
        var classes = new ClassFileImporter().importPackages("com.booksy.booking");
        ArchRuleDefinition.noClasses()
                .that().haveSimpleNameStartingWith("Customer")
                .should().dependOnClassesThat().haveSimpleNameContaining("Override")
                .orShould().dependOnClassesThat().haveSimpleName("BookingConflict")
                .check(classes);
        // and no customer request DTO carries an override field
        for (String dto : new String[] {"CustomerBookingCreateRequest", "CustomerBookingRescheduleRequest",
                "CartBookingCreateRequest", "RecurringBookingCreateRequest"}) {
            Class<?> c;
            try {
                c = Class.forName("com.booksy.booking.dto." + dto);
            } catch (ClassNotFoundException e) {
                throw new AssertionError(e);
            }
            assertThat(Arrays.stream(c.getDeclaredFields()).map(f -> f.getName().toLowerCase()))
                    .noneMatch(n -> n.contains("override"));
        }
    }
}
