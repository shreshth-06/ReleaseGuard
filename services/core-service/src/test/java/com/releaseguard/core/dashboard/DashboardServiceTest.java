package com.releaseguard.core.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import com.releaseguard.core.dashboard.Figures.Day;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class DashboardServiceTest {

    @Test
    void aRateNeedsResults() {
        assertThat(DashboardService.rate(0, 0)).isNull();
        assertThat(DashboardService.rate(0, 3)).hasToString("0.0");
        assertThat(DashboardService.rate(2, 1)).hasToString("66.7");
        assertThat(DashboardService.rate(5, 0)).hasToString("100.0");
    }

    @Test
    void everyDayOfThePeriodIsThere() {
        LocalDate first = LocalDate.of(2026, 2, 27);
        assertThat(DashboardService.days(List.of(new Day(first.plusDays(2), 3, 1, 0)), first, first.plusDays(3))).containsExactly(new Day(first, 0, 0, 0), new Day(first.plusDays(1), 0, 0, 0),
                new Day(LocalDate.of(2026, 3, 1), 3, 1, 0), new Day(LocalDate.of(2026, 3, 2), 0, 0, 0));
    }
}
