package com.booksy.business.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.booksy.business.dto.ReviewDto;
import com.booksy.business.model.Review;
import com.booksy.business.repository.ReviewRepository;

@ExtendWith(MockitoExtension.class)
class ReviewServiceTest {

    @Mock
    private ReviewRepository reviewRepository;

    @Mock
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Mock
    private com.booksy.booking.api.BookingRefs bookingRefs;

    private static final java.util.UUID REF_9 = java.util.UUID.fromString("6f1c2a3b-0000-4000-8000-000000000009");

    @InjectMocks
    private ReviewService reviewService;

    private static final Long BUSINESS_ID = 1L;
    private static final Long USER_ID = 100L;

    @BeforeEach
    void setUp() {
        // Setup handled by Mockito annotations
    }

    @Test
    @DisplayName("Should return empty list when no reviews exist for business")
    void testGetReviewsByBusinessId_NoReviews() {
        when(reviewRepository.findByBusinessId(BUSINESS_ID)).thenReturn(List.of());

        List<ReviewDto> reviews = reviewService.getReviewsByBusinessId(BUSINESS_ID);

        assertThat(reviews).isEmpty();
        verify(reviewRepository).findByBusinessId(BUSINESS_ID);
    }

    @Test
    @DisplayName("Should return reviews for a business ordered by creation date")
    void testGetReviewsByBusinessId_WithReviews() {
        Review review1 = Review.builder()
                .id(1L)
                .businessId(BUSINESS_ID)
                .userId(USER_ID)
                .rating(5)
                .comment("Great service!")
                .createdAt(LocalDateTime.now().minusDays(1))
                .build();

        Review review2 = Review.builder()
                .id(2L)
                .businessId(BUSINESS_ID)
                .userId(USER_ID + 1)
                .rating(4)
                .comment("Good experience")
                .createdAt(LocalDateTime.now())
                .build();

        when(reviewRepository.findByBusinessId(BUSINESS_ID)).thenReturn(List.of(review1, review2));

        List<ReviewDto> reviews = reviewService.getReviewsByBusinessId(BUSINESS_ID);

        assertThat(reviews).hasSize(2);
        assertThat(reviews.get(0).rating()).isEqualTo(5);
        assertThat(reviews.get(1).rating()).isEqualTo(4);
        verify(reviewRepository).findByBusinessId(BUSINESS_ID);
    }

    @Test
    @DisplayName("Should return false when business has no reviews")
    void testHasReviews_NoReviews() {
        when(reviewRepository.countByBusinessId(BUSINESS_ID)).thenReturn(0L);

        boolean hasReviews = reviewService.hasReviews(BUSINESS_ID);

        assertThat(hasReviews).isFalse();
        verify(reviewRepository).countByBusinessId(BUSINESS_ID);
    }

    @Test
    @DisplayName("Should return true when business has reviews")
    void testHasReviews_WithReviews() {
        when(reviewRepository.countByBusinessId(BUSINESS_ID)).thenReturn(3L);

        boolean hasReviews = reviewService.hasReviews(BUSINESS_ID);

        assertThat(hasReviews).isTrue();
        verify(reviewRepository).countByBusinessId(BUSINESS_ID);
    }

    @Test
    @DisplayName("Should create a new review")
    void testCreateReview() {
        Review savedReview = Review.builder()
                .id(1L)
                .businessId(BUSINESS_ID)
                .userId(USER_ID)
                .rating(5)
                .comment("Excellent!")
                .createdAt(LocalDateTime.now())
                .build();

        when(reviewRepository.save(org.mockito.ArgumentMatchers.any(Review.class))).thenReturn(savedReview);

        ReviewDto result = reviewService.createReview(BUSINESS_ID, USER_ID, 5, "Excellent!");

        assertThat(result).isNotNull();
        assertThat(result.id()).isEqualTo(1L);
        assertThat(result.businessId()).isEqualTo(BUSINESS_ID);
        assertThat(result.userId()).isEqualTo(USER_ID);
        assertThat(result.rating()).isEqualTo(5);
        assertThat(result.comment()).isEqualTo("Excellent!");
        verify(reviewRepository).save(org.mockito.ArgumentMatchers.any(Review.class));
    }

    // ── #299: submitReview guards ────────────────────────────────────────────

    private java.util.Map<String, Object> appt(String status, String email) {
        return java.util.Map.of("business_id", 1L, "staff_id", 7L, "status", status,
                "client_email", email == null ? "" : email);
    }

    @Test
    @DisplayName("submitReview: rejects a non-completed appointment (422)")
    void submitRejectsNonCompleted() {
        when(jdbc.queryForMap(org.mockito.ArgumentMatchers.contains("FROM appointments"), org.mockito.ArgumentMatchers.eq(9L)))
                .thenReturn(appt("CONFIRMED", "me@x.test"));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> reviewService.submitReview(1L, 9L, null, 5, "great", "me@x.test"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("completed");
    }

    @Test
    @DisplayName("submitReview: rejects a caller who is not the client (403)")
    void submitRejectsForeignCaller() {
        when(jdbc.queryForMap(org.mockito.ArgumentMatchers.contains("FROM appointments"), org.mockito.ArgumentMatchers.eq(9L)))
                .thenReturn(appt("COMPLETED", "owner@x.test"));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> reviewService.submitReview(1L, 9L, null, 5, "great", "someone@else.test"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("your own visit");
    }

    @Test
    @DisplayName("submitReview: rejects a second review for the same visit (409)")
    void submitRejectsDuplicate() {
        when(jdbc.queryForMap(org.mockito.ArgumentMatchers.contains("FROM appointments"), org.mockito.ArgumentMatchers.eq(9L)))
                .thenReturn(appt("COMPLETED", "me@x.test"));
        when(reviewRepository.existsByAppointmentId(9L)).thenReturn(true);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> reviewService.submitReview(1L, 9L, null, 5, "great", "me@x.test"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("already been reviewed");
    }

    @Test
    @DisplayName("submitReview: happy path defaults staff from the appointment")
    void submitHappyPath() {
        when(jdbc.queryForMap(org.mockito.ArgumentMatchers.contains("FROM appointments"), org.mockito.ArgumentMatchers.eq(9L)))
                .thenReturn(appt("COMPLETED", "me@x.test"));
        when(reviewRepository.existsByAppointmentId(9L)).thenReturn(false);
        when(reviewRepository.save(org.mockito.ArgumentMatchers.any(Review.class)))
                .thenAnswer(i -> { Review r = i.getArgument(0); r.setId(5L); return r; });

        org.mockito.Mockito.when(bookingRefs.publicIdOf(9L)).thenReturn(REF_9);
        ReviewDto out = reviewService.submitReview(1L, 9L, null, 4, "solid", "ME@x.test");

        assertThat(out.id()).isEqualTo(5L);
        assertThat(out.staffId()).isEqualTo(7L);
        // The review names its booking by the public UUID, not the numeric id (V119).
        assertThat(out.appointmentId()).isEqualTo(REF_9);
        assertThat(out.rating()).isEqualTo(4);
    }
}
