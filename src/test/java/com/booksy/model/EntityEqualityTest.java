package com.booksy.model;

import com.booksy.auth.model.User;
import com.booksy.booking.model.Appointment;
import com.booksy.business.model.Review;
import com.booksy.timeoff.model.TimeOff;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #31: {@code @Data} on a JPA entity derives equals()/hashCode() from every field,
 * so a not-yet-persisted entity's hash changes the moment its id is assigned and it
 * gets lost from any Set/Map it was added to. These entities now compare by id only.
 */
class EntityEqualityTest {

    @Test
    @DisplayName("two rows with the same id are equal; different ids are not")
    void equalityIsByIdForUser() {
        User a = User.builder().id(1L).email("a@x.test").build();
        User b = User.builder().id(1L).email("DIFFERENT@x.test").build();
        User c = User.builder().id(2L).email("a@x.test").build();

        assertThat(a).isEqualTo(b);
        assertThat(a).hasSameHashCodeAs(b);
        assertThat(a).isNotEqualTo(c);
    }

    @Test
    @DisplayName("assigning the id does not change the hashCode / lose the entity from a Set")
    void hashCodeStableAcrossIdAssignment() {
        Appointment appt = new Appointment();
        int hashBefore = appt.hashCode();

        Set<Appointment> set = new HashSet<>();
        set.add(appt);

        appt.setId(42L);               // "persist" assigns the id
        assertThat(appt.hashCode()).isEqualTo(hashBefore);
        assertThat(set).contains(appt); // still findable
    }

    @Test
    @DisplayName("two distinct transient entities (both id == null) are NOT equal")
    void transientEntitiesAreDistinct() {
        assertThat(new TimeOff()).isNotEqualTo(new TimeOff());
        assertThat(new Review()).isNotEqualTo(new Review());
    }
}
