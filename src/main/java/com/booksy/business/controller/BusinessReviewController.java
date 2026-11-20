package com.booksy.business.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.business.dto.ReviewDto;
import com.booksy.business.service.ReviewService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * A salon answering a review on its own page.
 *
 * Deliberately not under /api/reviews: that prefix is a tenant exemption
 * ({@code tenant.exempt-prefixes}), because a customer reviews their own visit and does
 * not own the business. Anything a *salon* does to a review therefore has to live under
 * /api/businesses/{id}, which the tenant filter maps to @self — otherwise any signed-in
 * account could post a reply in any salon's name.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}/reviews")
@RequiredArgsConstructor
@IdsOut(PublicIdKind.REVIEW)
public class BusinessReviewController {

    private final ReviewService reviews;
    private final com.booksy.business.service.ReviewReportService reports;

    /** Post or clear the salon's public answer. A blank reply removes it. */
    @PutMapping("/{reviewId}/reply")
    public ReviewDto reply(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.REVIEW) long reviewId,
                           @RequestBody Map<String, Object> body) {
        Object reply = body.get("reply");
        return reviews.reply(businessId, reviewId, reply == null ? null : String.valueOf(reply));
    }

    /** The salon asks the platform to look at a review. It cannot hide or delete it itself. */
    @com.booksy.platform.ids.api.IdsOut(value = PublicIdKind.REVIEW, skip = true)
    @PostMapping("/{reviewId}/report")
    public Map<String, Object> report(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.REVIEW) long reviewId,
                                      @RequestBody Map<String, Object> body) {
        return reports.open(businessId, reviewId,
                body.get("reason") == null ? null : String.valueOf(body.get("reason")),
                body.get("comment") == null ? null : String.valueOf(body.get("comment")));
    }

    /** Status of this salon's cases, newest per review. */
    @com.booksy.platform.ids.api.IdsOut(value = PublicIdKind.REVIEW, skip = true)
    @GetMapping("/reports")
    public List<Map<String, Object>> reports(@PathVariable long businessId) {
        return reports.forBusiness(businessId);
    }
}
