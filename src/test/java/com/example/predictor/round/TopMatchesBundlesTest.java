package com.example.predictor.round;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.predictor.domain.Competition;
import com.example.predictor.domain.FootballMatch;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Объединение топ-матчей в туры подборки.
 *
 * Ориентир — номера туров чемпионатов: в одну неделю у одной страны бывает два тура, у
 * другой ни одного. Туры разных стран, которые играются в близкие дни, идут одним туром
 * подборки; середина недели от выходных отделяется сама, потому что это другой номер тура.
 */
class TopMatchesBundlesTest {

    /** Для теста важны только турнир, номер тура и время начала. */
    private static FootballMatch match(String code, Integer matchday, String kickoff) {
        FootballMatch m = new FootballMatch(1L);
        set(m, "competition", competition(code));
        set(m, "matchday", matchday);
        set(m, "kickoffAt", Instant.parse(kickoff));
        return m;
    }

    private static Competition competition(String code) {
        Competition c = new Competition();
        set(c, "code", code);
        set(c, "name", code);
        return c;
    }

    private static void set(Object target, String field, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(field);
            f.setAccessible(true);
            f.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static TopMatchesService.Pick pick(String code, Integer matchday, String kickoff) {
        return new TopMatchesService.Pick(match(code, matchday, kickoff), 8, matchday);
    }

    /** Та же раскладка, что внутри сервиса, но без базы: проверяем именно правило. */
    private static List<TopMatchesService.Bundle> bundles(List<TopMatchesService.Pick> picks) {
        return TopMatchesService.bundleUp(picks, java.time.ZoneId.of("Europe/Moscow"));
    }

    @Test
    void weekendRoundsOfDifferentLeaguesBecomeOneBundle() {
        List<TopMatchesService.Bundle> bundles = bundles(List.of(
                pick("BL1", 12, "2026-11-27T19:30:00Z"),
                pick("PL", 14, "2026-11-28T15:00:00Z"),
                pick("SA", 13, "2026-11-29T17:00:00Z")));

        assertEquals(1, bundles.size());
        assertEquals(3, bundles.get(0).picks(TopMatchesService.MIN_MATCHES).size());
    }

    @Test
    void midweekRoundStaysSeparate() {
        List<TopMatchesService.Bundle> bundles = bundles(List.of(
                pick("PL", 14, "2026-11-28T15:00:00Z"),
                pick("PD", 14, "2026-11-29T20:00:00Z"),
                // середина следующей недели — это уже другой тур чемпионата
                pick("PL", 15, "2026-12-02T19:45:00Z"),
                pick("SA", 14, "2026-12-02T17:00:00Z")));

        assertEquals(2, bundles.size());
        assertEquals(2, bundles.get(0).picks(TopMatchesService.MIN_MATCHES).size());
        assertEquals(2, bundles.get(1).picks(TopMatchesService.MIN_MATCHES).size());
    }

    @Test
    void twoRoundsOfTheSameLeagueNeverShareABundle() {
        // даже если они близко по датам: два тура одного чемпионата — это два тура
        List<TopMatchesService.Bundle> bundles = bundles(List.of(
                pick("PL", 14, "2026-11-28T15:00:00Z"),
                pick("PL", 15, "2026-11-29T15:00:00Z")));

        assertEquals(2, bundles.size());
    }

    @Test
    void bundleIsNamedAfterItsFirstLeagueRound() {
        List<TopMatchesService.Bundle> bundles = bundles(List.of(
                pick("BL1", 12, "2026-11-27T19:30:00Z"),
                pick("PL", 14, "2026-11-28T15:00:00Z")));

        assertEquals("TOP:BL1-12", bundles.get(0).sourceKey());
    }

    @Test
    void matchWithoutMatchdayIsGroupedByItsDay() {
        List<TopMatchesService.Bundle> bundles = bundles(List.of(
                pick("PL", null, "2026-11-28T15:00:00Z")));

        assertEquals(1, bundles.size());
        assertTrue(bundles.get(0).sourceKey().startsWith("TOP:PL-d"), bundles.get(0).sourceKey());
    }

    @Test
    void picksInsideABundleGoByTime() {
        List<TopMatchesService.Bundle> bundles = bundles(List.of(
                pick("SA", 13, "2026-11-29T17:00:00Z"),
                pick("BL1", 12, "2026-11-27T19:30:00Z")));

        List<TopMatchesService.Pick> picks = bundles.get(0).picks(TopMatchesService.MIN_MATCHES);
        assertTrue(picks.get(0).match().getKickoffAt()
                .isBefore(picks.get(1).match().getKickoffAt()));
    }
}
