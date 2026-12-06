package com.booksy.platform.analytics.v2;

import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Analytics v2, BOOKINGS-CORE page. FULL admins only. */
@RestController
@RequestMapping("/api/admin/analytics/v2/bookings")
@PreAuthorize("hasRole('ADMIN')")
public class BookingsV2Controller {

    private final BookingsCoreService bookings;

    public BookingsV2Controller(BookingsCoreService bookings) {
        this.bookings = bookings;
    }

    @GetMapping("/summary")
    public Map<String, Object> summary(V2Query q) {
        return bookings.summary(q.window());
    }

    @GetMapping("/status-split")
    public Map<String, Object> statusSplit(V2Query q) {
        return bookings.statusSplit(q.window());
    }

    @GetMapping("/source-split")
    public Map<String, Object> sourceSplit(V2Query q) {
        return bookings.sourceSplit(q.window());
    }

    @GetMapping("/gmv")
    public Map<String, Object> gmv(V2Query q) {
        return bookings.gmv(q.window());
    }

    @GetMapping("/cancellations")
    public Map<String, Object> cancellations(V2Query q) {
        return bookings.cancellations(q.window());
    }

    @GetMapping("/no-show")
    public Map<String, Object> noShow(V2Query q) {
        return bookings.noShow(q.window());
    }

    @GetMapping("/lead-time")
    public Map<String, Object> leadTime(V2Query q) {
        return bookings.leadTime(q.window());
    }

    @GetMapping("/heatmap")
    public Map<String, Object> heatmap(V2Query q) {
        return bookings.heatmap(q.window());
    }

    @GetMapping("/repeat")
    public Map<String, Object> repeat(V2Query q) {
        return bookings.repeat(q.window(90));
    }

    @GetMapping("/reschedules")
    public Map<String, Object> reschedules(V2Query q) {
        return bookings.reschedules(q.window());
    }

    @GetMapping("/top-services")
    public Map<String, Object> topServices(V2Query q) {
        return bookings.topServices(q.window());
    }
}
