package com.booksy.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.api.BookingRefs;
import com.booksy.support.dto.CreateTicketRequest;
import com.booksy.support.dto.GuestTicketRequest;
import com.booksy.support.model.AuthorType;
import com.booksy.support.model.RequesterType;
import com.booksy.support.model.SupportTicket;
import com.booksy.support.model.TicketCategory;
import com.booksy.support.model.TicketPriority;
import com.booksy.support.model.TicketStatus;
import com.booksy.support.repository.SupportTicketRepository;
import com.booksy.support.service.GuestLinks;
import com.booksy.support.service.SupportMailer;
import com.booksy.support.service.SupportTicketService;
import com.booksy.support.service.SupportTicketService.Requester;

/** Ownership of tickets: who may open, read and answer which ticket. */
class SupportTicketServiceTest {

    private final SupportTicketRepository repo = mock(SupportTicketRepository.class);
    private final SupportMailer mailer = mock(SupportMailer.class);
    private final BookingRefs bookingRefs = mock(BookingRefs.class);
    private final GuestLinks links = new GuestLinks("test-secret", "http://site");
    private final SupportTicketService service = new SupportTicketService(repo, mailer, links, bookingRefs,
            mock(com.booksy.platform.ids.api.PublicIds.class));

    private static SupportTicket ticket(long id, RequesterType type, Long userId, Long businessId, TicketStatus status) {
        Instant now = Instant.now();
        return new SupportTicket(id, "BQ-" + (10000 + id), type, userId, businessId, "who@example.test", "Who",
                TicketCategory.OTHER, "subject", status, TicketPriority.NORMAL, null, null, "en",
                AuthorType.USER, now, now, now, null);
    }

    private static Requester customer(long id) {
        return new Requester(id, "c@example.test", "C", RequesterType.CUSTOMER, null, List.of(), "en");
    }

    private static Requester owner(long id, long... businesses) {
        List<Long> ids = java.util.Arrays.stream(businesses).boxed().toList();
        return new Requester(id, "o@example.test", "O", RequesterType.BUSINESS_OWNER, ids.get(0), ids, "en");
    }

    private static Requester staff(long id, long business) {
        return new Requester(id, "s@example.test", "S", RequesterType.STAFF, business, List.of(), "en");
    }

    private void signedInAs(long userId, String role, String email) {
        Map<String, Object> row = new java.util.HashMap<>();
        row.put("email", email);
        row.put("first_name", "A");
        row.put("last_name", "B");
        row.put("role", role);
        row.put("business_id", null);
        row.put("preferred_locale", "az");
        when(repo.userRow(userId)).thenReturn(Optional.of(row));
    }

    @Test
    void youSeeWhatYouOpenedAndNothingElse() {
        assertThat(SupportTicketService.canView(customer(1), ticket(1, RequesterType.CUSTOMER, 1L, null, TicketStatus.NEW))).isTrue();
        assertThat(SupportTicketService.canView(customer(1), ticket(2, RequesterType.CUSTOMER, 2L, null, TicketStatus.NEW))).isFalse();
        assertThat(SupportTicketService.canView(customer(1), ticket(3, RequesterType.GUEST, null, null, TicketStatus.NEW))).isFalse();
    }

    @Test
    void ownerSeesTheirTeamsTicketsButStaffOnlyTheirOwn() {
        SupportTicket byStaff = ticket(1, RequesterType.STAFF, 20L, 7L, TicketStatus.OPEN);
        assertThat(SupportTicketService.canView(owner(10, 7), byStaff)).isTrue();
        assertThat(SupportTicketService.canView(owner(10, 8), byStaff)).isFalse();
        // a colleague on the same team does not
        assertThat(SupportTicketService.canView(staff(21, 7), byStaff)).isFalse();
        assertThat(SupportTicketService.canView(staff(20, 7), byStaff)).isTrue();
    }

    @Test
    void aCustomersTicketAboutASalonsBookingIsNotVisibleToThatSalon() {
        SupportTicket byCustomer = ticket(1, RequesterType.CUSTOMER, 5L, 7L, TicketStatus.NEW);
        assertThat(SupportTicketService.canView(owner(10, 7), byCustomer)).isFalse();
    }

    @Test
    void readingSomeoneElsesTicketIsNotFoundNotForbidden() {
        signedInAs(1, "CUSTOMER", "c@example.test");
        when(repo.findByRef("BQ-10002")).thenReturn(Optional.of(ticket(2, RequesterType.CUSTOMER, 2L, null, TicketStatus.OPEN)));

        assertThatThrownBy(() -> service.get(1, "BQ-10002"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        assertThatThrownBy(() -> service.reply(1, "BQ-10002", "hi"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        verify(repo, never()).addMessage(anyLong(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void customerCannotAttachABookingThatIsNotTheirs() {
        signedInAs(1, "CUSTOMER", "c@example.test");
        when(bookingRefs.resolveOrNull("abc")).thenReturn(99L);
        when(repo.bookingBusinessForClient(99L, "c@example.test")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(1, new CreateTicketRequest("BOOKING", "s", "m", "abc", null)))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
        verify(repo, never()).insert(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void anAdminAccountCannotOpenATicketThroughTheUserEndpoint() {
        signedInAs(3, "ADMIN", "a@example.test");
        assertThatThrownBy(() -> service.requester(3))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
    }

    @Test
    void ownerWithABusinessIsABusinessOwnerAndStaffRowMakesStaff() {
        signedInAs(10, "BUSINESS_OWNER", "o@example.test");
        when(repo.ownedBusinessIds(10)).thenReturn(List.of(7L));
        assertThat(service.requester(10).type()).isEqualTo(RequesterType.BUSINESS_OWNER);
        assertThat(service.requester(10).businessId()).isEqualTo(7L);

        signedInAs(20, "BUSINESS_OWNER", "s@example.test");
        when(repo.ownedBusinessIds(20)).thenReturn(List.of());
        when(repo.staffBusinessIds(20)).thenReturn(List.of(7L));
        assertThat(service.requester(20).type()).isEqualTo(RequesterType.STAFF);
    }

    @Test
    void honeypotCreatesNothingAndSendsNothing() {
        var result = service.createAsGuest(new GuestTicketRequest("a@example.test", "A", "OTHER", "s", "m", "en", "http://spam"));
        assertThat(result).isNull();
        verify(repo, never()).insert(any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(mailer, never()).created(any(), any());
    }

    @Test
    void guestLinkNeedsTheRightSignature() {
        SupportTicket t = ticket(1, RequesterType.GUEST, null, null, TicketStatus.OPEN);
        when(repo.findByRef(t.ref())).thenReturn(Optional.of(t));

        assertThatThrownBy(() -> service.guestGet(t.ref(), "forged"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        assertThatThrownBy(() -> service.guestReply(t.ref(), null, "x"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        when(repo.messages(1, false)).thenReturn(List.of());
        assertThat(service.guestGet(t.ref(), links.token(t.ref(), t.email())).ticket().ref()).isEqualTo(t.ref());
    }

    @Test
    void closedTicketsRefuseReplies() {
        signedInAs(1, "CUSTOMER", "c@example.test");
        SupportTicket closed = ticket(1, RequesterType.CUSTOMER, 1L, null, TicketStatus.CLOSED);
        when(repo.findByRef(closed.ref())).thenReturn(Optional.of(closed));
        assertThatThrownBy(() -> service.reply(1, closed.ref(), "hello"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
    }

    @Test
    void replyReopensAResolvedTicket() {
        signedInAs(1, "CUSTOMER", "c@example.test");
        SupportTicket resolved = ticket(1, RequesterType.CUSTOMER, 1L, null, TicketStatus.RESOLVED);
        when(repo.findByRef(resolved.ref())).thenReturn(Optional.of(resolved));
        when(repo.findById(1)).thenReturn(Optional.of(resolved));
        when(repo.messages(1, false)).thenReturn(List.of());

        service.reply(1, resolved.ref(), "still broken");

        verify(repo).touch(1, AuthorType.USER, TicketStatus.OPEN);
    }
}
