package com.booksy.booking.controller;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.service.SlotDiscounts;

/** FG-W2-09: the marketplace's "Bu gün endirimli" rail. Anonymous, read-only, no customer data. */
@RestController
public class PublicOffersController {

    private final JdbcTemplate jdbc;

    public PublicOffersController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/public/studios/offers-today")
    public List<Map<String, Object>> offersToday() {
        return SlotDiscounts.today(jdbc);
    }
}
