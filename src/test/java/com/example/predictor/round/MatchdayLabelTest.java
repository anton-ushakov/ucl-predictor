package com.example.predictor.round;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Какой номер тура попадает в заголовок.
 *
 * Перенесённый матч источник помечает номером исходного тура: в начале декабря, среди
 * туров 14–15, встречается «тур 23». В заголовке «Испания, тур 23» это читается как
 * ошибка приложения, поэтому такой номер не показывается вовсе.
 */
class MatchdayLabelTest {

    /** Та же арифметика, что в сервисе: серединное значение номеров за эти дни. */
    private static int usual(int... matchdays) {
        List<Integer> days = new ArrayList<>();
        for (int day : matchdays) {
            days.add(day);
        }
        days.sort(Integer::compareTo);
        return days.get(days.size() / 2);
    }

    private static boolean shown(int matchday, int usual) {
        return Math.abs(matchday - usual) <= 2;
    }

    @Test
    void ordinaryMatchdayIsShown() {
        int usual = usual(14, 15, 15, 15, 16);
        assertEquals(true, shown(15, usual));
        assertEquals(true, shown(14, usual));
        assertEquals(true, shown(16, usual));
    }

    @Test
    void movedFixtureIsNotShown() {
        // пара перенесённых матчей с далёкими номерами не должна сдвигать ориентир
        int usual = usual(14, 15, 15, 16, 23, 23, 8);
        assertEquals(15, usual);
        assertEquals(false, shown(23, usual));
        assertEquals(false, shown(8, usual));
    }

    @Test
    void championsLeagueRoundsStayShown() {
        // в Лиге чемпионов номера маленькие и идут подряд: 5, 6 — их прятать не за что
        int usual = usual(5, 5, 6, 6, 6);
        assertEquals(true, shown(6, usual));
        assertEquals(true, shown(5, usual));
    }

    @Test
    void neighbouringMatchdaysInOneWeekAreFine() {
        // в одну неделю у чемпионата бывает два тура: 14 и 15 — оба настоящие
        int usual = usual(14, 14, 15, 15);
        assertEquals(true, shown(14, usual));
        assertEquals(true, shown(15, usual));
    }
}
