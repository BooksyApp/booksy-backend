package com.booksy.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.booksy.auth.api.AccessTokenApi;
import com.booksy.auth.model.User;
import com.booksy.auth.repository.UserRepository;
import com.booksy.staff.api.MembershipApi;

/** MULTI-ROLE: admin impersonation names the app; the role and salon in the token are that context's. */
class AccessTokenApiImplTest {

    private final UserRepository users = mock(UserRepository.class);
    private final JwtService jwt = mock(JwtService.class);
    private final MembershipApi memberships = mock(MembershipApi.class);
    private final AccessTokenApiImpl api = new AccessTokenApiImpl(jwt, users, new AccountContextService(memberships));

    @Test
    void customerBornStaffOpensAsCustomerOrAsStaffByTheExplicitApp() {
        User u = User.builder().id(5L).email("dual@x.test").role("CUSTOMER").build();
        when(users.findByEmail("dual@x.test")).thenReturn(Optional.of(u));
        when(memberships.salons(5L)).thenReturn(List.of(new MembershipApi.Salon(31L, "Salon", "TEAM", "Staff", List.of())));
        when(jwt.generateAccessToken(any(), any(), any(), any(), any())).thenReturn("jwt");

        AccessTokenApi.IssuedToken hub = api.issueFor("dual@x.test", "hub");
        assertThat(hub.role()).isEqualTo("STAFF");
        assertThat(hub.businessId()).isEqualTo(31L);
        verify(jwt).generateAccessToken("dual@x.test", "hub", "STAFF", 5L, 31L);

        AccessTokenApi.IssuedToken web = api.issueFor("dual@x.test", "web");
        assertThat(web.role()).isEqualTo("CUSTOMER");
        assertThat(web.businessId()).isNull();

        // no app named: the account's own, as before
        assertThat(api.issueFor("dual@x.test", null).role()).isEqualTo("CUSTOMER");
        assertThat(api.issueFor("nobody@x.test", "hub")).isNull();
        assertThat(api.issueFor("dual@x.test", "nonsense")).isNull();
    }

    @Test
    void namedSalonPicksThatSalonAndItsRoleOrRefusesAStrangerSalon() {
        User u = User.builder().id(7L).email("multi@x.test").role("BUSINESS_OWNER").build();
        when(users.findByEmail("multi@x.test")).thenReturn(Optional.of(u));
        when(memberships.salons(7L)).thenReturn(List.of(
                new MembershipApi.Salon(10L, "Own", "OWNER", "Owner", List.of()),
                new MembershipApi.Salon(20L, "Team", "TEAM", "Stylist", List.of())));
        when(jwt.generateAccessToken(any(), any(), any(), any(), any())).thenReturn("jwt");

        AccessTokenApi.IssuedToken team = api.issueFor("multi@x.test", "hub", 20L);
        assertThat(team.businessId()).isEqualTo(20L);
        assertThat(team.role()).isEqualTo("STAFF");
        verify(jwt).generateAccessToken("multi@x.test", "hub", "STAFF", 7L, 20L);
        assertThat(api.issueFor("multi@x.test", "hub", 10L).role()).isEqualTo("BUSINESS_OWNER");
        assertThat(api.issueFor("multi@x.test", "hub", 99L)).isNull();
    }
}
