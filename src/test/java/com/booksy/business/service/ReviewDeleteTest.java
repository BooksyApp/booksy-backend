package com.booksy.business.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.model.Review;
import com.booksy.business.repository.ReviewRepository;
import com.booksy.platform.security.AppAudience;

class ReviewDeleteTest {

    private final ReviewRepository repo = mock(ReviewRepository.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ReviewService svc = new ReviewService(repo, jdbc, null, null);

    private Review review(LocalDateTime created) {
        Review r = Review.builder().id(5L).businessId(1L).appointmentId(9L).rating(4).createdAt(created).build();
        when(repo.findById(5L)).thenReturn(Optional.of(r));
        when(jdbc.queryForList("SELECT client_email FROM appointments WHERE id = ?", String.class, 9L))
                .thenReturn(List.of("client@x.az"));
        return r;
    }

    @Test
    void authorDeletes() {
        Review r = review(LocalDateTime.now().minusDays(2));
        svc.deleteMine(5L, "CLIENT@x.az");
        verify(repo).delete(r);
    }

    @Test
    void businessOwnerGets403() {
        review(LocalDateTime.now().minusDays(2));
        assertThatThrownBy(() -> svc.deleteMine(5L, "owner@salon.az"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(repo, never()).delete(any());
    }

    @Test
    void afterThirtyDaysRefused() {
        review(LocalDateTime.now().minusDays(31));
        assertThatThrownBy(() -> svc.deleteMine(5L, "client@x.az")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> svc.updateMine(5L, 5, "x", "client@x.az")).isInstanceOf(ResponseStatusException.class);
        verify(repo, never()).delete(any());
    }

    @Test
    void hubTokensAreRefusedForReviewWrites() {
        assertThat(AppAudience.allowedFor("DELETE", "/api/reviews/abc")).containsOnly(AppAudience.WEB);
        assertThat(AppAudience.allowedFor("PUT", "/api/reviews/abc")).containsOnly(AppAudience.WEB);
    }
}
