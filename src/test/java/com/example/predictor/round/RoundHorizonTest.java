package com.example.predictor.round;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.predictor.domain.FootballMatch;
import java.lang.reflect.Field;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Тур открывается участникам за неделю до своего первого матча. */
class RoundHorizonTest {

    private static final Instant NOW = Instant.parse("2026-12-18T16:00:00Z");

    private static FootballMatch at(Instant kickoff) {
        FootballMatch m = new FootballMatch(1L);
        try {
            Field f = FootballMatch.class.getDeclaredField("kickoffAt");
            f.setAccessible(true);
            f.set(m, kickoff);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return m;
    }

    @Test
    void roundWithinAWeekIsOpen() {
        assertTrue(RoundHorizon.openToMembers(
                List.of(at(NOW.plus(Duration.ofDays(6)))), NOW));
    }

    @Test
    void roundFurtherThanAWeekIsHidden() {
        assertFalse(RoundHorizon.openToMembers(
                List.of(at(NOW.plus(Duration.ofDays(8)))), NOW));
    }

    @Test
    void firstMatchDecidesEvenIfOthersAreLater() {
        // тур растянут с пятницы на понедельник: открыт по пятничному матчу
        assertTrue(RoundHorizon.openToMembers(List.of(
                at(NOW.plus(Duration.ofDays(10))), at(NOW.plus(Duration.ofDays(5)))), NOW));
    }

    @Test
    void roundAlreadyGoingIsOpen() {
        assertTrue(RoundHorizon.openToMembers(List.of(at(NOW.minus(Duration.ofDays(1)))), NOW));
    }

    @Test
    void opensExactlyAWeekBeforeFirstMatch() {
        Instant first = NOW.plus(Duration.ofDays(20));
        assertEquals(first.minus(Duration.ofDays(7)), RoundHorizon.opensAt(List.of(at(first))));
        assertNull(RoundHorizon.opensAt(List.of()));
        assertFalse(RoundHorizon.openToMembers(List.of(), NOW));
    }
}
