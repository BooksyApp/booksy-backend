package com.booksy.staff.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.staff.api.TeamLoginApi;

/** {@link TeamLoginApi}: a plain column update, the staff row itself stays. */
@Service
@RequiredArgsConstructor
public class TeamLoginApiImpl implements TeamLoginApi {

    private final JdbcTemplate jdbc;

    @Override
    @Transactional
    public int unlinkUser(long userId) {
        return jdbc.update("UPDATE staff SET user_id = NULL, updated_at = NOW() WHERE user_id = ?", userId);
    }

    @Override
    @Transactional
    public int unlinkBusiness(long businessId) {
        return jdbc.update("UPDATE staff SET user_id = NULL, updated_at = NOW() "
                + "WHERE business_id = ? AND user_id IS NOT NULL", businessId);
    }
}
