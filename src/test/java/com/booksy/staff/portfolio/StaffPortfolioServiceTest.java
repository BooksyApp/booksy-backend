package com.booksy.staff.portfolio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.storage.ImageStorage;

/** FG-W2-29: a salon can only ever touch its own staff's portfolio; files leave with their rows. */
class StaffPortfolioServiceTest {

    private static final long SALON = 1L, OTHER_SALON = 2L, STAFF = 7L, PHOTO = 9L, USER = 100L;
    private static final UUID U = UUID.fromString("3f1c2a7e-9b4d-4c11-8e2f-5a6b7c8d9e01");

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ImageStorage images = mock(ImageStorage.class);
    private final StaffPortfolioService svc = new StaffPortfolioService(jdbc, images);

    private void staffBelongsTo(long businessId) {
        when(jdbc.queryForObject(contains("FROM staff WHERE id = ? AND business_id = ?"), eq(Integer.class), eq(STAFF), anyLong()))
                .thenAnswer(inv -> inv.getArgument(3, Long.class) == businessId ? 1 : 0);
    }

    private static void assertStatus(Runnable call, HttpStatus status) {
        assertThatThrownBy(call::run).isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(status));
    }

    @Test
    void anotherSalonsStaffIsNotFoundOnEveryEndpoint() {
        staffBelongsTo(SALON);
        assertStatus(() -> svc.list(OTHER_SALON, STAFF), HttpStatus.NOT_FOUND);
        assertStatus(() -> svc.add(OTHER_SALON, STAFF, USER, ImageStorage.urlOf(U), null, null), HttpStatus.NOT_FOUND);
        assertStatus(() -> svc.update(OTHER_SALON, STAFF, PHOTO, "x", null), HttpStatus.NOT_FOUND);
        assertStatus(() -> svc.delete(OTHER_SALON, STAFF, PHOTO), HttpStatus.NOT_FOUND);
        assertStatus(() -> svc.reorder(OTHER_SALON, STAFF, List.of(PHOTO)), HttpStatus.NOT_FOUND);
        verifyNoInteractions(images);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void aPhotoOfAnotherStaffOrSalonCannotBeDeleted() {
        staffBelongsTo(SALON);
        when(jdbc.queryForList(contains("SELECT upload_id"), eq(UUID.class), eq(PHOTO), eq(STAFF), eq(SALON)))
                .thenReturn(List.of());
        assertStatus(() -> svc.delete(SALON, STAFF, PHOTO), HttpStatus.NOT_FOUND);
        verify(images, never()).delete(any());
    }

    @Test
    void deletingTheLastUseRemovesTheFile() {
        staffBelongsTo(SALON);
        when(jdbc.queryForList(contains("SELECT upload_id"), eq(UUID.class), eq(PHOTO), eq(STAFF), eq(SALON)))
                .thenReturn(List.of(U));
        when(jdbc.queryForObject(contains("WHERE upload_id = ?"), eq(Integer.class), eq(U))).thenReturn(0);
        svc.delete(SALON, STAFF, PHOTO);
        verify(jdbc).update(contains("DELETE FROM staff_portfolio_photos"), eq(PHOTO), eq(STAFF), eq(SALON));
        verify(images).delete(U);
    }

    @Test
    void anotherSalonsServiceCannotBeTagged() {
        staffBelongsTo(SALON);
        when(images.requireOwned(eq(USER), eq(ImageStorage.Purpose.STAFF_PORTFOLIO), any())).thenReturn(List.of(U));
        when(jdbc.queryForObject(contains("FROM services"), eq(Integer.class), eq(55L), eq(SALON))).thenReturn(0);
        assertStatus(() -> svc.add(SALON, STAFF, USER, ImageStorage.urlOf(U), "Balayage", 55L),
                HttpStatus.UNPROCESSABLE_ENTITY);
        verify(jdbc, never()).queryForObject(contains("INSERT"), eq(Long.class), any(Object[].class));
    }

    @Test
    void uploadsAreCheckedAsTheCallersPortfolioUploads() {
        staffBelongsTo(SALON);
        when(images.requireOwned(eq(USER), eq(ImageStorage.Purpose.STAFF_PORTFOLIO), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "not yours"));
        assertStatus(() -> svc.add(SALON, STAFF, USER, ImageStorage.urlOf(U), null, null), HttpStatus.UNPROCESSABLE_ENTITY);
    }

    @Test
    void reorderMustNameEveryPhotoOnce() {
        staffBelongsTo(SALON);
        when(jdbc.queryForList(contains("SELECT id FROM staff_portfolio_photos"), eq(Long.class), eq(STAFF), eq(SALON)))
                .thenReturn(List.of(1L, 2L, 3L));
        assertStatus(() -> svc.reorder(SALON, STAFF, List.of(1L, 2L)), HttpStatus.UNPROCESSABLE_ENTITY);
        assertStatus(() -> svc.reorder(SALON, STAFF, List.of(1L, 2L, 2L)), HttpStatus.UNPROCESSABLE_ENTITY);
        // A photo of someone else smuggled into the list.
        assertStatus(() -> svc.reorder(SALON, STAFF, List.of(1L, 2L, 99L)), HttpStatus.UNPROCESSABLE_ENTITY);
        verify(jdbc, never()).update(contains("SET position"), any(Object[].class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void reorderWritesPositionsScopedToTheSalonAndStaff() {
        staffBelongsTo(SALON);
        when(jdbc.queryForList(contains("SELECT id FROM staff_portfolio_photos"), eq(Long.class), eq(STAFF), eq(SALON)))
                .thenReturn(List.of(1L, 2L));
        when(jdbc.query(anyString(), any(RowMapper.class), eq(SALON), eq(STAFF))).thenReturn(List.of());
        svc.reorder(SALON, STAFF, List.of(2L, 1L));
        verify(jdbc).update(contains("SET position = ? WHERE id = ? AND staff_id = ? AND business_id = ?"), eq(0), eq(2L), eq(STAFF), eq(SALON));
        verify(jdbc).update(contains("SET position = ? WHERE id = ? AND staff_id = ? AND business_id = ?"), eq(1), eq(1L), eq(STAFF), eq(SALON));
    }

    @Test
    void captionIsTrimmedAndCapped() {
        assertThat(StaffPortfolioService.caption("  Ombre  ")).isEqualTo("Ombre");
        assertThat(StaffPortfolioService.caption("   ")).isNull();
        assertStatus(() -> StaffPortfolioService.caption("x".repeat(201)), HttpStatus.BAD_REQUEST);
    }

    @Test
    @SuppressWarnings("unchecked")
    void publicQueriesOnlyShowActiveStaffOfThatSalon() {
        svc.publicPortfolio(SALON, STAFF);
        verify(jdbc).query(contains("JOIN staff s ON s.id = p.staff_id AND s.business_id = p.business_id "
                + "AND COALESCE(s.is_active, true) = true WHERE p.business_id = ? AND p.staff_id = ?"),
                any(RowMapper.class), eq(SALON), eq(STAFF));
    }
}
