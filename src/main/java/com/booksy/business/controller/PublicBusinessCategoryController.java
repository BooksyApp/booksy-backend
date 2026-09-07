package com.booksy.business.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The categories a salon can belong to.
 *
 * They used to be two hardcoded arrays in the signup wizard and a free-text box on the
 * business profile, so the same trade was stored three different ways and the customer
 * app — which groups salons by this field — showed each spelling as its own category.
 * Public, because the customer app needs the list to label and order its category rows
 * before anyone has signed in.
 */
@RestController
@RequestMapping("/api/public/business-categories")
@RequiredArgsConstructor
public class PublicBusinessCategoryController {

    private final JdbcTemplate jdbc;

    @GetMapping
    public List<Map<String, Object>> list() {
        return jdbc.queryForList(
                "SELECT slug, name FROM business_categories WHERE active ORDER BY sort_order, name");
    }
}
