package com.example.predictor.round;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.predictor.domain.Competition;
import com.example.predictor.domain.FootballMatch;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Какие матчи попадают в тур подборки.
 *
 * Правило относительное: из каждого чемпионата три пары с наименьшей суммой мест. Если
 * в туре вышло меньше минимума из настроек группы, добираем следующие по силе — иначе
 * играют один-два чемпионата, прогноз получался из трёх матчей.
 */
class TopMatchesSelectionTest {

    private static final String KICKOFF = "2026-11-28T15:00:00Z";

    private static void set(Object target, String field, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(field);
            f.setAccessible(true);
            f.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Матч с заданной суммой мест; время нужно только для порядка внутри тура. */
    private static TopMatchesService.Pick pick(String code, int placesSum, int minute) {
        // лучшее место неизвестно: для правила «три лучших пары» важна только сумма
        return pick(code, placesSum, placesSum / 2, minute);
    }

    /** Матч с заданной суммой мест и местом сильнейшей из двух команд. */
    private static TopMatchesService.Pick pick(String code, int placesSum, int bestPlace,
                                               int minute) {
        FootballMatch m = new FootballMatch(1L);
        Competition c = new Competition();
        set(c, "code", code);
        set(c, "name", code);
        set(m, "competition", c);
        set(m, "matchday", 14);
        set(m, "kickoffAt", Instant.parse(KICKOFF).plusSeconds(minute * 60L));
        return new TopMatchesService.Pick(m, placesSum, bestPlace, 14);
    }

    /** Тур одного чемпионата с парами заданной силы. */
    private static TopMatchesService.LeagueRound league(String code, int... sums) {
        List<TopMatchesService.Pick> picks = new ArrayList<>();
        int minute = 0;
        for (int sum : sums) {
            picks.add(pick(code, sum, minute += 10));
        }
        return new TopMatchesService.LeagueRound(code, "14", picks,
                picks.get(0).match().getKickoffAt());
    }

    private static List<Integer> sums(List<TopMatchesService.Pick> picks) {
        List<Integer> out = new ArrayList<>();
        for (TopMatchesService.Pick p : picks) {
            out.add(p.placesSum());
        }
        out.sort(Integer::compareTo);
        return out;
    }

    @Test
    void threeBestPairsOfEachLeague() {
        List<TopMatchesService.Pick> chosen = TopMatchesService.select(List.of(
                league("PL", 25, 3, 14, 7, 30),
                league("SA", 9, 21, 5, 12, 33),
                league("PD", 4, 18, 11, 27, 31)), TopMatchesService.MIN_MATCHES);

        assertEquals(9, chosen.size());
        assertEquals(List.of(3, 4, 5, 7, 9, 11, 12, 14, 18), sums(chosen));
    }

    @Test
    void weakRoundStillGivesPairs() {
        // Порога больше нет: даже когда сильных пар нет вовсе, подборка собирается.
        // Матчей мало, до восьми не добрать, поэтому берутся все, что есть.
        List<TopMatchesService.Pick> chosen = TopMatchesService.select(List.of(
                league("PL", 29, 31, 33, 35)), TopMatchesService.MIN_MATCHES);
        assertEquals(List.of(29, 31, 33, 35), sums(chosen));
    }

    @Test
    void threeBestWhenEightAlreadyReached() {
        // восемь уже есть — лишнего из чемпионата не берём, даже если матчи остались
        List<TopMatchesService.Pick> chosen = TopMatchesService.select(List.of(
                league("PL", 3, 8, 13, 16, 24),
                league("SA", 5, 10, 15, 19, 26),
                league("PD", 4, 9, 14, 18, 25)), TopMatchesService.MIN_MATCHES);
        assertEquals(9, chosen.size());
        assertEquals(List.of(3, 4, 5, 8, 9, 10, 13, 14, 15), sums(chosen));
    }

    @Test
    void smallRoundIsFilledUpToEight() {
        // играют два чемпионата: шести матчей мало, добираем до восьми
        List<TopMatchesService.Pick> chosen = TopMatchesService.select(List.of(
                league("PL", 3, 8, 13, 16, 24),
                league("SA", 5, 10, 15, 19, 26)), TopMatchesService.MIN_MATCHES);

        assertEquals(8, chosen.size());
        assertEquals(List.of(3, 5, 8, 10, 13, 15, 16, 19), sums(chosen));
    }

    @Test
    void fillingAddsOneFromEveryLeague() {
        // добор идёт проходом: по одному матчу из каждого чемпионата, где тур есть
        List<TopMatchesService.Pick> chosen = TopMatchesService.select(List.of(
                league("PL", 3, 8, 13, 16),
                league("SA", 5, 10, 15, 19)), TopMatchesService.MIN_MATCHES);
        assertEquals(8, chosen.size());
        assertTrue(sums(chosen).contains(16));
        assertTrue(sums(chosen).contains(19));
    }

    @Test
    void passIsNotCutShortOnTheEighthMatch() {
        // Семь матчей: трое из Англии, трое из Италии и единственный из Испании. Проход
        // добирает по матчу из Англии и Италии разом — иначе у одной страны оказалось бы
        // четыре матча, у другой три, без всякой причины, кроме порядка перебора.
        List<TopMatchesService.Pick> chosen = TopMatchesService.select(List.of(
                league("PL", 3, 8, 13, 16),
                league("SA", 5, 10, 15, 19),
                league("PD", 4)), TopMatchesService.MIN_MATCHES);
        assertEquals(9, chosen.size());
        assertTrue(sums(chosen).contains(16));
        assertTrue(sums(chosen).contains(19));
    }

    @Test
    void secondPassRunsWhenOnePassIsNotEnough() {
        // один чемпионат: 3 → 4 → 5 → … пока не наберётся восемь
        List<TopMatchesService.Pick> chosen = TopMatchesService.select(List.of(
                league("PL", 1, 2, 3, 4, 5, 6, 7, 8, 9, 10)), TopMatchesService.MIN_MATCHES);
        assertEquals(8, chosen.size());
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8), sums(chosen));
    }

    @Test
    void whenThereAreNotEnoughMatchesTakesWhatThereIs() {
        List<TopMatchesService.Pick> chosen = TopMatchesService.select(List.of(
                league("PL", 6, 12),
                league("SA", 9)), TopMatchesService.MIN_MATCHES);
        assertEquals(3, chosen.size());
    }

    @Test
    void bigRoundIsNotTrimmedToEight() {
        // пять чемпионатов дают пятнадцать матчей: восемь — это нижняя граница, не верхняя
        List<TopMatchesService.Pick> chosen = TopMatchesService.select(List.of(
                league("PL", 3, 8, 13, 20),
                league("SA", 5, 10, 15, 22),
                league("PD", 4, 9, 14, 21),
                league("BL1", 6, 11, 16, 23),
                league("FL1", 7, 12, 17, 24)), TopMatchesService.MIN_MATCHES);
        assertEquals(15, chosen.size());
    }

    @Test
    void theMinimumComesFromTheGroup() {
        // та же неделя, разные группы: у одной минимум десять, у другой четыре
        List<TopMatchesService.LeagueRound> week = List.of(
                league("PL", 3, 8, 13, 16, 24),
                league("SA", 5, 10, 15, 19, 26));

        assertEquals(10, TopMatchesService.select(week, 10).size());
        assertEquals(6, TopMatchesService.select(week, 4).size());
    }

    @Test
    void availableSaysHowManyThereAreAtAll() {
        // по этому числу и говорится, что больше в туре не сыграют
        TopMatchesService.Bundle bundle = new TopMatchesService.Bundle("TOP:PL-14",
                java.time.LocalDate.of(2026, 11, 28),
                List.of(league("PL", 3, 8), league("SA", 5, 10, 15)));
        assertEquals(5, bundle.available());
        assertEquals(5, bundle.picks(8).size());
    }

    @Test
    void equalSumsGoByTheBetterTeam() {
        // 5-10 и 7-8: сумма одна, но в первой паре играет пятая команда — она и важнее
        List<TopMatchesService.Pick> picks = new ArrayList<>(List.of(
                pick("PL", 15, 7, 10),   // 7-8
                pick("PL", 15, 5, 20),   // 5-10
                pick("PL", 15, 6, 30))); // 6-9
        picks.sort(TopMatchesService.BY_IMPORTANCE);
        assertEquals(List.of(5, 6, 7), List.of(picks.get(0).bestPlace(),
                picks.get(1).bestPlace(), picks.get(2).bestPlace()));
    }

    @Test
    void theBetterTeamWinsAPlaceInTheRound() {
        // в чемпионате берём три пары: при равной сумме пара с лучшей командой проходит,
        // а 7-8 остаётся за бортом
        List<TopMatchesService.Pick> chosen = TopMatchesService.select(List.of(
                new TopMatchesService.LeagueRound("PL", "14", new ArrayList<>(List.of(
                        pick("PL", 3, 1, 10),    // 1-2
                        pick("PL", 15, 7, 20),   // 7-8
                        pick("PL", 15, 5, 30),   // 5-10
                        pick("PL", 15, 4, 40))), // 4-11
                        java.time.Instant.parse(KICKOFF))), 3);
        List<Integer> best = new ArrayList<>();
        for (TopMatchesService.Pick p : chosen) {
            best.add(p.bestPlace());
        }
        best.sort(Integer::compareTo);
        assertEquals(List.of(1, 4, 5), best);
    }

    @Test
    void picksInsideTheRoundGoByTime() {
        List<TopMatchesService.Pick> chosen = TopMatchesService.select(List.of(
                league("PL", 25, 3, 14)), TopMatchesService.MIN_MATCHES);
        for (int i = 1; i < chosen.size(); i++) {
            assertTrue(!chosen.get(i).match().getKickoffAt()
                    .isBefore(chosen.get(i - 1).match().getKickoffAt()));
        }
    }
}
