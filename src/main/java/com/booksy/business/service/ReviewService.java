package com.booksy.business.service;

import com.booksy.business.dto.ReviewDto;
import com.booksy.business.model.Review;
import com.booksy.business.repository.ReviewRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewService {

    private final ReviewRepository reviewRepository;

    /**
     * Fetches all reviews for a given business, ordered by creation date (newest first).
     */
    @Transactional(readOnly = true)
    public List<ReviewDto> getReviewsByBusinessId(Long businessId) {
        log.debug("Fetching reviews for business [{}]", businessId);
        List<Review> reviews = reviewRepository.findByBusinessId(businessId);
        log.debug("Found {} reviews for business [{}]", reviews.size(), businessId);
        return reviews.stream()
                .map(this::toDto)
                .toList();
    }

    /**
     * Returns true if a business has at least one review.
     */
    @Transactional(readOnly = true)
    public boolean hasReviews(Long businessId) {
        long count = reviewRepository.countByBusinessId(businessId);
        return count > 0;
    }

    /**
     * Creates a new review for a business.
     */
    @Transactional
    public ReviewDto createReview(Long businessId, Long userId, Integer rating, String comment) {
        log.info("Creating review for business [{}] by user [{}] with rating [{}]", businessId, userId, rating);

        Review review = Review.builder()
                .businessId(businessId)
                .userId(userId)
                .rating(rating)
                .comment(comment)
                .build();

        review = reviewRepository.save(review);
        log.info("Review created with id [{}] for business [{}]", review.getId(), businessId);
        return toDto(review);
    }

    private ReviewDto toDto(Review review) {
        return new ReviewDto(
                review.getId(),
                review.getBusinessId(),
                review.getUserId(),
                review.getRating(),
                review.getComment(),
                review.getCreatedAt()
        );
    }
}
