package com.booksy.growth.service;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** #304: a client's saved businesses, keyed by their JWT email. */
@Service
public class FavoritesService {

    private final JdbcTemplate jdbc;

    public FavoritesService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void add(String email, long businessId) {
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM businesses WHERE id = ?", Integer.class, businessId);
        if (exists == null || exists == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        }
        jdbc.update("INSERT INTO client_favorites (user_email, business_id) VALUES (?, ?) "
                + "ON CONFLICT (user_email, business_id) DO NOTHING", email, businessId);
    }

    @Transactional
    public void remove(String email, long businessId) {
        jdbc.update("DELETE FROM client_favorites WHERE user_email = ? AND business_id = ?", email, businessId);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(String email) {
        return jdbc.queryForList(
                // The cover photo and rating come along so the saved list looks like the
                // rest of the app rather than a column of names — a customer saved a place
                // they liked the look of, so showing them the look of it is the point.
                "SELECT f.business_id, b.name, b.address, b.category, b.cover_image_url, "
                + "f.created_at, "
                + "(SELECT ROUND(AVG(r.rating)::numeric, 1) FROM reviews r "
                + " WHERE r.business_id = b.id AND r.hidden = false) "
                + "    AS rating_average, "
                + "(SELECT COUNT(*) FROM reviews r WHERE r.business_id = b.id AND r.hidden = false) AS review_count "
                + "FROM client_favorites f JOIN businesses b ON b.id = f.business_id "
                + "WHERE f.user_email = ? ORDER BY f.created_at DESC", email);
    }
}
