package com.booksy.business.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.booksy.business.controller.PublicStudioController;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;
import com.booksy.platform.ids.web.IdsOutAdvice;
import com.booksy.platform.ids.web.PublicIdFlipper;
import com.booksy.staff.api.PortfolioPhoto;
import com.booksy.staff.api.StaffPortfolioApi;

/**
 * FG-W2-29: the public "Works" endpoints — anonymous, ids leave as public UUIDs only, and a
 * suspended salon or someone who is not its active staff answers 404.
 */
class PublicStaffPortfolioTest {

    private static final long SALON = 1L, STAFF = 7L, SERVICE = 3L, PHOTO = 9L;
    private static final UUID STAFF_U = UUID.fromString("00000000-0000-4000-8000-000000000007");
    private static final UUID SERVICE_U = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID PHOTO_U = UUID.fromString("00000000-0000-4000-8000-000000000009");
    private static final String URL = "/api/public/uploads/3f1c2a7e-9b4d-4c11-8e2f-5a6b7c8d9e01.jpg";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final StaffPortfolioApi portfolios = mock(StaffPortfolioApi.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        PublicStudioService studios = new PublicStudioService(jdbc, mock(ReviewService.class),
                mock(com.booksy.growth.api.PromotionApi.class));
        studios.setPortfolios(portfolios);
        PublicIds ids = mock(PublicIds.class);
        when(ids.toPublicAll(eq(PublicIdKind.STAFF_PORTFOLIO_PHOTO), any())).thenReturn(Map.of(PHOTO, PHOTO_U));
        when(ids.toPublicAll(eq(PublicIdKind.STAFF), any())).thenReturn(Map.of(STAFF, STAFF_U));
        when(ids.toPublicAll(eq(PublicIdKind.SERVICE), any())).thenReturn(Map.of(SERVICE, SERVICE_U));
        ObjectMapper om = new ObjectMapper().findAndRegisterModules();
        mvc = MockMvcBuilders.standaloneSetup(new PublicStudioController(studios))
                .setControllerAdvice(new IdsOutAdvice(new PublicIdFlipper(ids, om)))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(om))
                .build();
        List<PortfolioPhoto> photos = List.of(new PortfolioPhoto(PHOTO, STAFF, URL, "Balayage", SERVICE, 0));
        when(portfolios.publicPortfolio(SALON)).thenReturn(photos);
        when(portfolios.publicPortfolio(SALON, STAFF)).thenReturn(photos);
    }

    private void salonOpen(boolean open) {
        when(jdbc.queryForObject(contains("suspended_at IS NULL"), eq(Integer.class), eq(SALON))).thenReturn(open ? 1 : 0);
    }

    @Test
    void salonPortfolioLeavesWithPublicIdsOnly() throws Exception {
        salonOpen(true);
        mvc.perform(get("/api/public/studios/1/portfolio")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(PHOTO_U.toString()))
                .andExpect(jsonPath("$[0].staffId").value(STAFF_U.toString()))
                .andExpect(jsonPath("$[0].serviceId").value(SERVICE_U.toString()))
                .andExpect(jsonPath("$[0].url").value(URL))
                .andExpect(jsonPath("$[0].caption").value("Balayage"))
                .andExpect(jsonPath("$[0].position").value(0));
    }

    @Test
    void staffPortfolioOfAnActiveMember() throws Exception {
        salonOpen(true);
        when(portfolios.isActiveStaffOf(SALON, STAFF)).thenReturn(true);
        mvc.perform(get("/api/public/studios/1/staff/7/portfolio")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(PHOTO_U.toString()))
                .andExpect(jsonPath("$[0].staffId").value(STAFF_U.toString()));
    }

    @Test
    void staffOfAnotherSalonOrInactiveIs404() throws Exception {
        salonOpen(true);
        when(portfolios.isActiveStaffOf(SALON, STAFF)).thenReturn(false);
        mvc.perform(get("/api/public/studios/1/staff/7/portfolio")).andExpect(status().isNotFound());
    }

    @Test
    void suspendedSalonIs404() throws Exception {
        salonOpen(false);
        when(portfolios.isActiveStaffOf(SALON, STAFF)).thenReturn(true);
        mvc.perform(get("/api/public/studios/1/portfolio")).andExpect(status().isNotFound());
        mvc.perform(get("/api/public/studios/1/staff/7/portfolio")).andExpect(status().isNotFound());
    }
}
