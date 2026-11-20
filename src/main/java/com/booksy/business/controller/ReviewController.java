package com.booksy.business.controller;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.dto.CreateReviewRequest;
import com.booksy.business.dto.ReviewDto;
import com.booksy.business.service.ReviewService;
import com.booksy.business.service.ReviewService.RatingSummary;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * #299: business / staff reviews.
 *
 *   POST /api/reviews                          submit a review for a completed visit (client JWT)
 *   GET  /api/reviews/business/{id}            list a business's reviews (public)
 *   GET  /api/reviews/staff/{id}               list a staff member's reviews (public)
 *   GET  /api/reviews/business/{id}/summary    {count, average} (public)
 *   GET  /api/reviews/staff/{id}/summary       {count, average} (public)
 */
@RestController
@RequestMapping("/api/reviews")
@IdsOut(PublicIdKind.REVIEW)
public class ReviewController {

    private final ReviewService reviews;
    private final com.booksy.booking.api.BookingRefs bookingRefs;

    public ReviewController(ReviewService reviews, com.booksy.booking.api.BookingRefs bookingRefs) {
        this.reviews = reviews;
        this.bookingRefs = bookingRefs;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ReviewDto submit(@Valid @RequestBody CreateReviewRequest body, Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return reviews.submitReview(body.businessId(), bookingRefs.resolve(body.appointmentId()), body.staffId(),
                body.rating(), body.comment(), auth.getName(), body.photos());
    }

    /** The caller's own review of one visit, or 204 when they have not left one. */
    @GetMapping("/appointment/{appointmentId}")
    public ResponseEntity<ReviewDto> mineForAppointment(@PathVariable("appointmentId") String appointmentRef, Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return reviews.findMineForAppointment(bookingRefs.resolve(appointmentRef), auth.getName())
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    /** Revise a review already left. People change their minds; the rating should follow. */
    @PutMapping("/{reviewId}")
    public ReviewDto update(@PathVariable @IdOf(PublicIdKind.REVIEW) long reviewId, @RequestBody Map<String, Object> body,
                            Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        Object rating = body.get("rating");
        Object comment = body.get("comment");
        return reviews.updateMine(reviewId,
                rating instanceof Number n ? n.intValue() : null,
                comment == null ? null : String.valueOf(comment),
                auth.getName());
    }

    /** The author withdraws their review (customer JWT only; hub tokens are refused by AppAudience). */
    @DeleteMapping("/{reviewId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable @IdOf(PublicIdKind.REVIEW) long reviewId, Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        reviews.deleteMine(reviewId, auth.getName());
    }

    @GetMapping("/business/{businessId}")
    public List<ReviewDto> byBusiness(@PathVariable Long businessId) {
        return reviews.getReviewsByBusinessId(businessId);
    }

    @GetMapping("/staff/{staffId}")
    public List<ReviewDto> byStaff(@PathVariable @IdOf(PublicIdKind.STAFF) Long staffId) {
        return reviews.getReviewsByStaffId(staffId);
    }

    @GetMapping("/business/{businessId}/summary")
    public Map<String, Object> businessSummary(@PathVariable Long businessId) {
        return toMap(reviews.businessSummary(businessId));
    }

    @GetMapping("/staff/{staffId}/summary")
    public Map<String, Object> staffSummary(@PathVariable @IdOf(PublicIdKind.STAFF) Long staffId) {
        return toMap(reviews.staffSummary(staffId));
    }

    private static Map<String, Object> toMap(RatingSummary s) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("count", s.count());
        m.put("average", s.average() == null ? null
                : Math.round(s.average() * 10.0) / 10.0);
        return m;
    }
}
