package com.booksy.booking.service;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** #187: only legal appointment status transitions are permitted. */
class BookingStateMachineTest {

    @Test
    void legalTransitions() {
        assertThatCode(() -> BookingStateMachine.assertCanTransition("PENDING", "CONFIRMED")).doesNotThrowAnyException();
        assertThatCode(() -> BookingStateMachine.assertCanTransition("PENDING", "CANCELLED")).doesNotThrowAnyException();
        assertThatCode(() -> BookingStateMachine.assertCanTransition("CONFIRMED", "COMPLETED")).doesNotThrowAnyException();
        assertThatCode(() -> BookingStateMachine.assertCanTransition("CONFIRMED", "CANCELLED")).doesNotThrowAnyException();
    }

    @Test
    void sameStateIsANoOp() {
        assertThatCode(() -> BookingStateMachine.assertCanTransition("CONFIRMED", "CONFIRMED")).doesNotThrowAnyException();
        assertThatCode(() -> BookingStateMachine.assertCanTransition("CANCELLED", "CANCELLED")).doesNotThrowAnyException();
    }

    @Test
    void nullFromIsTreatedAsPending() {
        assertThatCode(() -> BookingStateMachine.assertCanTransition(null, "CONFIRMED")).doesNotThrowAnyException();
    }

    @Test
    void illegalTransitionsAreConflict() {
        assertThatThrownBy(() -> BookingStateMachine.assertCanTransition("CANCELLED", "CONFIRMED"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
        assertThatThrownBy(() -> BookingStateMachine.assertCanTransition("COMPLETED", "CANCELLED"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
        assertThatThrownBy(() -> BookingStateMachine.assertCanTransition("CANCELLED", "COMPLETED"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
    }

    @Test
    void noShowIsReachableFromPendingAndConfirmedAndIsTerminal() {
        assertThatCode(() -> BookingStateMachine.assertCanTransition("PENDING", "NO_SHOW")).doesNotThrowAnyException();
        assertThatCode(() -> BookingStateMachine.assertCanTransition("CONFIRMED", "NO_SHOW")).doesNotThrowAnyException();
        assertThatThrownBy(() -> BookingStateMachine.assertCanTransition("NO_SHOW", "CONFIRMED"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
        assertThatThrownBy(() -> BookingStateMachine.assertCanTransition("COMPLETED", "NO_SHOW"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
    }
}
