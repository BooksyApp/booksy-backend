package com.booksy.business.service;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.dto.ReviewDto;
import com.booksy.business.model.Review;
import com.booksy.business.repository.ReviewRepository;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewService {

    private final ReviewRepository reviewRepository;
    private final JdbcTemplate jdbc;
    private final com.booksy.booking.api.BookingRefs bookingRefs;
    private final com.booksy.platform.storage.ImageStorage images;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.notification.api.SalonPushApi salonPush;

    /** Most photos a customer can attach to one review. */
    static final int MAX_REVIEW_PHOTOS = 3;

    /** Aggregate rating for a business or a staff member. */
    public record RatingSummary(long count, Double average) {}

    @Transactional(readOnly = true)
    public List<ReviewDto> getReviewsByBusinessId(Long businessId) {
        return reviewRepository.findByBusinessId(businessId).stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public List<ReviewDto> getReviewsByStaffId(Long staffId) {
        return reviewRepository.findByStaffId(staffId).stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public boolean hasReviews(Long businessId) {
        return reviewRepository.countByBusinessId(businessId) > 0;
    }

    @Transactional(readOnly = true)
    public RatingSummary businessSummary(Long businessId) {
        return toSummary(reviewRepository.aggregateByBusinessId(businessId));
    }

    @Transactional(readOnly = true)
    public RatingSummary staffSummary(Long staffId) {
        return toSummary(reviewRepository.aggregateByStaffId(staffId));
    }

    /**
     * Internal/admin create — no appointment guard. Kept for existing callers.
     */
    @Transactional
    public ReviewDto createReview(Long businessId, Long userId, Integer rating, String comment) {
        Review review = Review.builder()
                .businessId(businessId).userId(userId).rating(rating).comment(comment)
                .build();
        return toDto(reviewRepository.save(review));
    }

    /**
     * #299: a client submits a review for a visit. The caller (by JWT email) must be
     * the client of a COMPLETED appointment at {@code businessId}, and a visit can be
     * reviewed only once. When {@code staffId} is not given it defaults to the
     * appointment's assigned staff.
     */
    @Transactional
    public ReviewDto submitReview(Long businessId, long appointmentId, Long staffId,
                                  Integer rating, String comment, String callerEmail) {
        return submitReview(businessId, appointmentId, staffId, rating, comment, callerEmail, List.of());
    }

    /**
     * As above, with up to three photos the customer uploaded for it (POST /api/uploads,
     * purpose REVIEW). Each must be their own upload; anything else fails the review.
     */
    public ReviewDto submitReview(Long businessId, long appointmentId, Long staffId,
                                  Integer rating, String comment, String callerEmail, List<String> photos) {
        if (photos != null && photos.size() > MAX_REVIEW_PHOTOS) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "A review can have at most " + MAX_REVIEW_PHOTOS + " photos.");
        }
        Map<String, Object> appt;
        try {
            appt = jdbc.queryForMap(
                    "SELECT business_id, staff_id, status, client_email, visit_id FROM appointments WHERE id = ?",
                    appointmentId);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Appointment not found: " + appointmentId);
        }
        long apptBusiness = ((Number) appt.get("business_id")).longValue();
        if (apptBusiness != businessId) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Appointment " + appointmentId + " does not belong to business " + businessId);
        }
        if (!"COMPLETED".equalsIgnoreCase(String.valueOf(appt.get("status")))) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Only a completed appointment can be reviewed");
        }
        Object apptEmail = appt.get("client_email");
        if (callerEmail == null || apptEmail == null
                || !callerEmail.equalsIgnoreCase(apptEmail.toString())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You can only review your own visit");
        }
        if (reviewRepository.existsByAppointmentId(appointmentId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This visit has already been reviewed");
        }
        // A visit booked with several services is one visit: one review, once every service
        // that is still on has been done.
        if (appt.get("visit_id") != null) {
            Integer reviewed = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM reviews r JOIN appointments a ON a.id = r.appointment_id WHERE a.visit_id = ?",
                    Integer.class, appt.get("visit_id"));
            if (reviewed != null && reviewed > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This visit has already been reviewed");
            }
            Integer open = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM appointments WHERE visit_id = ? AND status NOT IN ('COMPLETED', 'CANCELLED')",
                    Integer.class, appt.get("visit_id"));
            if (open != null && open > 0) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Every service of this visit has to be finished before it can be reviewed");
            }
        }

        Long resolvedStaff = staffId;
        if (resolvedStaff == null && appt.get("staff_id") != null) {
            long s = ((Number) appt.get("staff_id")).longValue();
            if (s > 0) resolvedStaff = s;
        }

        // user_id was never set here, so reviews landed anonymous and unattributable: no
        // client could name the author, and the GDPR export (which selects reviews by
        // user_id) could never find a customer's own reviews.
        Long userId = null;
        try {
            List<Long> ids = jdbc.queryForList(
                    "SELECT id FROM users WHERE LOWER(email) = LOWER(?) LIMIT 1", Long.class, callerEmail);
            if (!ids.isEmpty()) userId = ids.get(0);
        } catch (Exception e) {
            log.warn("Could not resolve reviewer for {}: {}", com.booksy.platform.LogMask.email(callerEmail), e.toString());
        }

        // Checked before anything is saved: a photo that is not theirs fails the whole review.
        List<java.util.UUID> photoIds = photos == null || photos.isEmpty() || images == null
                ? List.of()
                : images.requireOwned(userId, com.booksy.platform.storage.ImageStorage.Purpose.REVIEW, photos);
        Review review = Review.builder()
                .businessId(businessId)
                .userId(userId)
                .appointmentId(appointmentId)
                .staffId(resolvedStaff)
                .rating(rating)
                .comment(comment)
                .build();
        review = reviewRepository.save(review);
        if (salonPush != null) {
            try {
                salonPush.notifyTeam(businessId, resolvedStaff, com.booksy.notification.api.SalonPushApi.REVIEW_NEW, "Yeni rəy: " + "★".repeat(Math.max(1, Math.min(5, rating))),
                        comment == null ? "" : (comment.length() > 140 ? comment.substring(0, 140) + "…" : comment),
                        java.util.Map.of("route", "/section/reviews"));
            } catch (Exception e) { log.warn("Review push failed: {}", e.toString()); }
        }
        if (!photoIds.isEmpty()) {
            List<java.util.UUID> ids = photoIds;
            for (int i = 0; i < ids.size(); i++) {
                jdbc.update("INSERT INTO review_photos (review_id, upload_id, position) VALUES (?,?,?) "
                        + "ON CONFLICT DO NOTHING", review.getId(), ids.get(i), i);
            }
        }
        log.info("Review {} submitted for appointment {} (business {}, staff {})",
                review.getId(), appointmentId, businessId, resolvedStaff);
        return toDto(review);
    }

    private RatingSummary toSummary(Object[] agg) {
        // aggregate query returns a single row [count, avg]; some providers wrap it once more.
        Object[] row = (agg != null && agg.length == 1 && agg[0] instanceof Object[] inner) ? inner : agg;
        long count = row != null && row[0] != null ? ((Number) row[0]).longValue() : 0L;
        Double avg = row != null && row[1] != null ? ((Number) row[1]).doubleValue() : null;
        return new RatingSummary(count, avg);
    }

    /**
     * The caller's own review of one visit, or empty. Without this the app could only
     * discover an existing review by trying to create one and reading the 409 — so it
     * offered a blank star row on a visit the customer had already reviewed, and their
     * own words were invisible to them.
     */
    @Transactional(readOnly = true)
    public java.util.Optional<ReviewDto> findMineForAppointment(long appointmentId, String callerEmail) {
        java.util.Optional<Review> own = reviewRepository.findByAppointmentId(appointmentId);
        if (own.isEmpty()) {
            // Opened from another appointment of the same visit: it is the same review.
            try {
                List<Long> ids = jdbc.queryForList(
                        "SELECT r.id FROM reviews r JOIN appointments a ON a.id = r.appointment_id "
                        + "WHERE a.visit_id IS NOT NULL AND a.visit_id = (SELECT visit_id FROM appointments WHERE id = ?) LIMIT 1",
                        Long.class, appointmentId);
                if (!ids.isEmpty()) own = reviewRepository.findById(ids.get(0));
            } catch (Exception ignored) {
                // falls through to "no review"
            }
        }
        return own.filter(r -> ownedBy(r, callerEmail)).map(this::toDto);
    }

    /**
     * Change a rating or comment already left. People revise an opinion, and the
     * alternative was a customer stuck with a rating they regretted and a salon stuck
     * with a complaint that had since been resolved.
     */
    @Transactional
    public ReviewDto updateMine(long reviewId, Integer rating, String comment, String callerEmail) {
        Review r = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Review not found"));
        if (!ownedBy(r, callerEmail)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You can only change your own review");
        }
        requireEditable(r);
        if (rating != null) r.setRating(rating);
        // Null leaves the comment alone; empty string clears it, so a customer can take
        // words back without losing the rating.
        if (comment != null) r.setComment(comment.isBlank() ? null : comment);
        // updatedAt is maintained by @PreUpdate on the entity.
        return toDto(reviewRepository.save(r));
    }

    /** A review can be changed or withdrawn by its author for this many days after it was left. */
    static final int EDIT_WINDOW_DAYS = 30;

    private static void requireEditable(Review r) {
        if (r.getCreatedAt() != null
                && r.getCreatedAt().isBefore(java.time.LocalDateTime.now().minusDays(EDIT_WINDOW_DAYS))) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "A review can only be changed or deleted within " + EDIT_WINDOW_DAYS + " days");
        }
    }

    /**
     * The author withdraws their review. Only the customer who wrote it, within 30 days; the
     * salon (even its owner) can never delete one. The rating averages are computed live, so
     * they follow. The salon's reply goes with the review it answered.
     */
    @Transactional
    public void deleteMine(long reviewId, String callerEmail) {
        Review r = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Review not found"));
        if (!ownedBy(r, callerEmail)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You can only delete your own review");
        }
        requireEditable(r);
        reviewRepository.delete(r);
    }

    /**
     * The salon's public answer to a review. Blank clears it — a reply posted in haste
     * should be removable, and deleting the customer's review to undo it is not an option.
     *
     * Tenant-scoped by the /api filter, so the caller already owns this business; the
     * check here is that the review belongs to the business they named.
     */
    @Transactional
    public ReviewDto reply(long businessId, long reviewId, String reply) {
        Review r = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Review not found"));
        if (r.getBusinessId() == null || r.getBusinessId() != businessId) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This review belongs to another business");
        }
        boolean clearing = reply == null || reply.isBlank();
        r.setReply(clearing ? null : reply.trim());
        r.setRepliedAt(clearing ? null : java.time.LocalDateTime.now());
        return toDto(reviewRepository.save(r));
    }

    /** Ownership is the appointment's client_email — the same test submitReview applies. */
    private boolean ownedBy(Review r, String callerEmail) {
        if (callerEmail == null || r.getAppointmentId() == null) return false;
        try {
            List<String> emails = jdbc.queryForList(
                    "SELECT client_email FROM appointments WHERE id = ?", String.class, r.getAppointmentId());
            return !emails.isEmpty() && callerEmail.equalsIgnoreCase(emails.get(0));
        } catch (Exception e) {
            return false;
        }
    }

    private ReviewDto toDto(Review r) {
        return new ReviewDto(r.getId(), r.getBusinessId(), r.getUserId(), r.getStaffId(),
                r.getAppointmentId() == null ? null : bookingRefs.publicIdOf(r.getAppointmentId()), r.getRating(), r.getComment(), r.getCreatedAt(),
                authorNameOf(r.getUserId()), r.getReply(), r.getRepliedAt(),
                serviceNameOf(r.getAppointmentId()), staffNameOf(r.getStaffId()), photosOf(r.getId()),
                staffAvatarOf(r.getStaffId()), servicesOf(r.getAppointmentId()));
    }

    /** Every service of the reviewed visit (just the one for an ordinary booking), in time order. */
    private List<ReviewDto.ServiceRef> servicesOf(Long appointmentId) {
        if (appointmentId == null) return List.of();
        try {
            return jdbc.query(
                    "SELECT s.name, st.name AS staff_name FROM appointments a "
                    + "JOIN services s ON s.id = a.service_id LEFT JOIN staff st ON st.id = a.staff_id "
                    + "WHERE (a.id = ? OR (a.visit_id IS NOT NULL AND a.visit_id = (SELECT visit_id FROM appointments WHERE id = ?))) "
                    + "AND a.status <> 'CANCELLED' ORDER BY a.start_time, a.id",
                    (rs, i) -> new ReviewDto.ServiceRef(rs.getString("name"), rs.getString("staff_name")),
                    appointmentId, appointmentId);
        } catch (Exception e) {
            return List.of();
        }
    }

    /** The review's photo URLs, in the order the customer added them. */
    private List<String> photosOf(Long reviewId) {
        if (reviewId == null) return List.of();
        return jdbc.queryForList("SELECT upload_id FROM review_photos WHERE review_id = ? ORDER BY position",
                        java.util.UUID.class, reviewId).stream()
                .map(com.booksy.platform.storage.ImageStorage::urlOf).toList();
    }

    /** First name only — enough to make a review a person, not a published identity. */
    private String authorNameOf(Long userId) {
        if (userId == null) return null;
        try {
            List<String> names = jdbc.queryForList(
                    "SELECT first_name FROM users WHERE id = ?", String.class, userId);
            return names.isEmpty() || names.get(0) == null || names.get(0).isBlank() ? null : names.get(0);
        } catch (Exception e) {
            return null;   // a nameless review still reads fine
        }
    }

    /** The service the reviewed visit was for. Null rather than a failure: the review still reads. */
    private String serviceNameOf(Long appointmentId) {
        if (appointmentId == null) return null;
        try {
            List<String> names = jdbc.queryForList(
                    "SELECT s.name FROM appointments a JOIN services s ON s.id = a.service_id "
                    + "WHERE a.id = ?", String.class, appointmentId);
            return names.isEmpty() ? null : names.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    /** Who did the work. */
    private String staffAvatarOf(Long staffId) {
        if (staffId == null || staffId <= 0) return null;
        try {
            List<String> urls = jdbc.queryForList(
                    "SELECT NULLIF(avatar_url, '') FROM staff WHERE id = ?", String.class, staffId);
            return urls.isEmpty() ? null : urls.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    private String staffNameOf(Long staffId) {
        if (staffId == null || staffId <= 0) return null;
        try {
            List<String> names = jdbc.queryForList(
                    "SELECT name FROM staff WHERE id = ?", String.class, staffId);
            return names.isEmpty() ? null : names.get(0);
        } catch (Exception e) {
            return null;
        }
    }
}
