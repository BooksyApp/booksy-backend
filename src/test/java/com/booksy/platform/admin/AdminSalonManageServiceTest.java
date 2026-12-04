package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalTime;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class AdminSalonManageServiceTest {

    @Test
    void serviceDurationMustBeFiveToSevenTwentyAndAMultipleOfFive() {
        assertThat(AdminSalonManageService.validDuration(5, true)).isEqualTo(5);
        assertThat(AdminSalonManageService.validDuration("720", true)).isEqualTo(720);
        for (Object bad : new Object[] {0, 4, 7, 725, -5, "abc", 12.5}) {
            assertThatThrownBy(() -> AdminSalonManageService.validDuration(bad, true))
                    .isInstanceOf(ResponseStatusException.class);
        }
    }

    @Test
    void servicePriceCannotBeNegativeButZeroIsFine() {
        assertThat(AdminSalonManageService.validPrice("0", true)).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(AdminSalonManageService.validPrice(12.5, true)).isEqualByComparingTo("12.5");
        assertThatThrownBy(() -> AdminSalonManageService.validPrice(-1, true))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> AdminSalonManageService.validPrice("x", true))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void nameIsOneToOneHundredTwentyChars() {
        assertThat(AdminSalonManageService.validName("  Saç kəsimi ", true)).isEqualTo("Saç kəsimi");
        assertThatThrownBy(() -> AdminSalonManageService.validName("  ", true)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> AdminSalonManageService.validName("x".repeat(121), true))
                .isInstanceOf(ResponseStatusException.class);
        assertThatCode(() -> AdminSalonManageService.validName("x".repeat(120), true)).doesNotThrowAnyException();
    }

    @Test
    void hoursTimesParseAsHhMm() {
        assertThat(AdminSalonManageService.time("09:30")).isEqualTo(LocalTime.of(9, 30));
        assertThat(AdminSalonManageService.time("")).isNull();
        assertThatThrownBy(() -> AdminSalonManageService.time("9h")).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void photoIsCoverWhenItsUrlIsTheSalonCover() {
        assertThat(AdminSalonManageService.photoRow(1, "/u/a.jpg", 0, "/u/a.jpg")).containsEntry("isCover", true);
        assertThat(AdminSalonManageService.photoRow(2, "/u/b.jpg", 1, "/u/a.jpg")).containsEntry("isCover", false);
        assertThat(AdminSalonManageService.photoRow(2, "/u/b.jpg", 1, null)).containsEntry("isCover", false);
    }
}
