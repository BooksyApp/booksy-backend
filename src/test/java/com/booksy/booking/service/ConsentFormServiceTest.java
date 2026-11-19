package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.web.server.ResponseStatusException;

/** FG-W4-02: answers are checked against their field, and sensitive ones are shown to the right people. */
class ConsentFormServiceTest {

    private static Map<String, Object> field(String key, String type, boolean required, boolean sensitive, String options) {
        Map<String, Object> f = new HashMap<>();
        f.put("field_key", key);
        f.put("field_type", type);
        f.put("label_en", key + " label");
        f.put("label_az", "az " + key);
        f.put("label_ru", "");
        f.put("options", options);
        f.put("required", required);
        f.put("sensitive", sensitive);
        return f;
    }

    private static void assertBad(Runnable call) {
        assertThatThrownBy(call::run)
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    /** FG-W4-02: the confirmation email carries the open form link of the visit, and no other. */
    @Test
    void fillLinkIsTheOpenSubmissionOfTheVisit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(contains("consent_submissions"), eq(String.class), any(), any(), any()))
                .thenReturn(List.of("tok123"));
        ConsentFormService svc = new ConsentFormService(jdbc, null);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "customerWebUrl", "https://getbooqi.tech/");
        assertThat(svc.fillLinkForAppointment(7L)).isEqualTo("https://getbooqi.tech/forms?t=tok123");
        when(jdbc.queryForList(contains("consent_submissions"), eq(String.class), any(), any(), any()))
                .thenReturn(List.of());
        assertThat(svc.fillLinkForAppointment(7L)).isNull();
    }

    @Test
    void requiredFieldMustBeAnswered() {
        List<Map<String, Object>> fields = List.of(field("allergy", "TEXT", true, false, null));
        assertBad(() -> ConsentFormService.validate(fields, Map.of(), "en"));
        assertBad(() -> ConsentFormService.validate(fields, Map.of("allergy", "  "), "en"));
    }

    @Test
    void consentMustBeTickedWhenRequired() {
        List<Map<String, Object>> fields = List.of(field("agree", "CONSENT", true, false, null));
        assertBad(() -> ConsentFormService.validate(fields, Map.of("agree", false), "en"));
        List<ConsentFormService.Stored> ok = ConsentFormService.validate(fields, Map.of("agree", true), "en");
        assertThat(ok).extracting(ConsentFormService.Stored::value).containsExactly("yes");
    }

    @Test
    void choiceMustBeOneOfTheOptions() {
        List<Map<String, Object>> fields = List.of(field("skin", "CHOICE", false, false, "dry\noily"));
        assertBad(() -> ConsentFormService.validate(fields, Map.of("skin", "combination"), "en"));
        assertThat(ConsentFormService.validate(fields, Map.of("skin", "oily"), "en"))
                .extracting(ConsentFormService.Stored::value).containsExactly("oily");
    }

    @Test
    void unknownQuestionIsRefused() {
        List<Map<String, Object>> fields = List.of(field("agree", "CONSENT", false, false, null));
        assertBad(() -> ConsentFormService.validate(fields, Map.of("other", true), "en"));
    }

    @Test
    void yesNoAndDatesAreNormalised() {
        assertThat(ConsentFormService.normalise("YES_NO", true, List.of(), "x")).isEqualTo("yes");
        assertThat(ConsentFormService.normalise("YES_NO", "No", List.of(), "x")).isEqualTo("no");
        assertThat(ConsentFormService.normalise("DATE", "2026-11-20", List.of(), "x")).isEqualTo("2026-11-20");
        assertBad(() -> ConsentFormService.normalise("DATE", "20/11/2026", List.of(), "x"));
    }

    @Test
    void labelFollowsTheLocaleAndFallsBack() {
        Map<String, Object> f = field("k", "TEXT", false, false, null);
        assertThat(ConsentFormService.labelFor(f, "az")).isEqualTo("az k");
        assertThat(ConsentFormService.labelFor(f, "ru")).isEqualTo("k label");
        assertThat(ConsentFormService.labelFor(f, null)).isEqualTo("k label");
    }

    /** A team member who did the visit sees its sensitive answers; another team member does not. */
    @Test
    void sensitiveAnswersAreShownOnlyToTheStaffWhoDidTheVisit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ConsentFormService svc = new ConsentFormService(jdbc, null);
        long salon = 5L;
        long client = 7L;
        when(jdbc.query(contains("FROM clients"), any(ResultSetExtractor.class), eq(client))).thenReturn(salon);
        when(jdbc.query(contains("owner_id FROM businesses"), any(ResultSetExtractor.class), eq(salon))).thenReturn(99L);
        Map<String, Object> me = new HashMap<>();
        me.put("id", 12L);
        me.put("role", "STAFF");
        me.put("is_owner", false);
        me.put("name", "staff");
        when(jdbc.queryForList(contains("FROM staff s"), eq(salon), eq(40L))).thenReturn(List.of(me));

        Map<String, Object> mine = submission(1L, "mine", 12L);
        Map<String, Object> others = submission(2L, "theirs", 13L);
        when(jdbc.queryForList(contains("FROM consent_submissions cs"), eq(client))).thenReturn(List.of(mine, others));
        when(jdbc.queryForList(contains("FROM consent_answers"), eq(1L))).thenReturn(List.of(answer("medical")));
        when(jdbc.queryForList(contains("FROM consent_answers"), eq(2L))).thenReturn(List.of(answer("medical")));

        List<Map<String, Object>> out = svc.clientSubmissions(client, 40L);

        assertThat(out).hasSize(2);
        Map<String, Object> seen = (Map<String, Object>) ((List<?>) out.get(0).get("answers")).get(0);
        Map<String, Object> hidden = (Map<String, Object>) ((List<?>) out.get(1).get("answers")).get(0);
        assertThat(seen).containsEntry("hidden", false).containsEntry("value", "asthma");
        assertThat(hidden).containsEntry("hidden", true).containsEntry("value", null);
    }

    private static Map<String, Object> submission(long id, String publicId, long staffId) {
        Map<String, Object> s = new HashMap<>();
        s.put("id", id);
        s.put("public_id", publicId);
        s.put("staff_id", staffId);
        s.put("signed_name", "Ann Client");
        s.put("signed_at", Timestamp.valueOf("2026-11-20 10:00:00"));
        s.put("form_name", "Consent");
        return s;
    }

    private static Map<String, Object> answer(String key) {
        Map<String, Object> a = new HashMap<>();
        a.put("field_key", key);
        a.put("field_type", "TEXT");
        a.put("label", "Health");
        a.put("sensitive", true);
        a.put("value", "asthma");
        return a;
    }
}
