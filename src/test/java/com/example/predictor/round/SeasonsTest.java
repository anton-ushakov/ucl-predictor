package com.example.predictor.round;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.predictor.domain.GroupSeason;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Сезон тура: по футбольному календарю или по сезонам, которые завела группа. */
class SeasonsTest {

    @Test
    void seasonRunsFromJulyToJune() {
        assertEquals("2026/2027", Seasons.of(LocalDate.of(2026, 11, 29)));
        assertEquals("2026/2027", Seasons.of(LocalDate.of(2027, 5, 20)));
        assertEquals("2026/2027", Seasons.of(LocalDate.of(2026, 7, 1)));
        // тридцатое июня ещё прошлый сезон, первое июля — уже новый
        assertEquals("2025/2026", Seasons.of(LocalDate.of(2026, 6, 30)));
        assertEquals("2027/2028", Seasons.of(LocalDate.of(2027, 7, 1)));
    }

    @Test
    void groupSeasonsWinWhenTheyExist() {
        List<GroupSeason> own = List.of(
                new GroupSeason(1L, "Осень", LocalDate.of(2026, 8, 1), null, null),
                new GroupSeason(1L, "Весна", LocalDate.of(2027, 2, 1), null, null));

        assertEquals("Осень", Seasons.of(LocalDate.of(2026, 11, 29), own));
        assertEquals("Весна", Seasons.of(LocalDate.of(2027, 3, 10), own));
    }

    @Test
    void roundOlderThanAnySeasonFallsBackToTheCalendar() {
        List<GroupSeason> own = List.of(
                new GroupSeason(1L, "Осень", LocalDate.of(2026, 8, 1), null, null));

        assertEquals("2025/2026", Seasons.of(LocalDate.of(2026, 3, 1), own));
    }

    @Test
    void noSeasonsMeansCalendar() {
        assertEquals("2026/2027", Seasons.of(LocalDate.of(2026, 11, 29), List.of()));
        assertEquals("2026/2027", Seasons.of(LocalDate.of(2026, 11, 29), null));
    }
}
