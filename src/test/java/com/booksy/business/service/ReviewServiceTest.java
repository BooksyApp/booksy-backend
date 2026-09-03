package com.booksy.business.service;

import com.booksy.business.dto.ReviewDto;
import com.booksy.business.model.Review;
import com.booksy.business.repository.ReviewRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReviewServiceTest {

    @Mock
    private ReviewRepository reviewRepository;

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
}
