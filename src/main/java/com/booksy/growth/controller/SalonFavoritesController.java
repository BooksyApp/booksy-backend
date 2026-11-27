package com.booksy.growth.controller;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.service.FavoritesService;

/**
 * Salon side of the customers' favourites: how many people saved this salon ("Saxlayanlar"),
 * and how many of them in the current month. Counts only, never who.
 *
 *   GET /api/businesses/{businessId}/favorites/summary  ->  {favoriteCount, newFavoritesThisMonth}
 */
@RestController
@RequestMapping("/api/businesses/{businessId}/favorites")
public class SalonFavoritesController {

    private final FavoritesService favorites;

    public SalonFavoritesController(FavoritesService favorites) {
        this.favorites = favorites;
    }

    @GetMapping("/summary")
    public Map<String, Object> summary(@PathVariable long businessId) {
        return favorites.summaryForBusiness(businessId);
    }
}
