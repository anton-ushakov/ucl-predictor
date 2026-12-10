package com.example.predictor.round;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.predictor.domain.Tiebreaker;
import com.example.predictor.scoring.Scoring;
import com.example.predictor.standings.StandingsCalculator;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/** Шансы выиграть и проиграть тур, пока он идёт. */
class RoundChancesTest {

    private static final Instant SAVED = Instant.parse("2026-12-07T10:00:00Z");
    private static final List<Tiebreaker> TIES = List.of(Tiebreaker.EXACT_SCORES);

    private static StandingsCalculator.Guess guess(long user, long match, int h, int a) {
        return new StandingsCalculator.Guess(user, match, h, a, SAVED.plusSeconds(user));
    }

    @Test
    void decidedRoundGivesCertainty() {
        // всё сыграно: Аня угадала точный счёт, Боря нет — никакой случайности
        List<StandingsCalculator.FinishedMatch> fixed =
                List.of(new StandingsCalculator.FinishedMatch(1, 2, 1));
        List<StandingsCalculator.Guess> guesses = List.of(guess(10, 1, 2, 1), guess(20, 1, 0, 3));
        List<RoundDtos.Chance> chances = RoundChances.estimate(fixed, List.of(), guesses,
                List.of(10L, 20L), TIES, Scoring.DEFAULT, Map.of(), Set.of(), false, 1);

        assertEquals(1.0, chances.get(0).win());
        assertEquals(0.0, chances.get(0).lose());
        assertEquals(0.0, chances.get(1).win());
        assertEquals(1.0, chances.get(1).lose());
    }

    @Test
    void leaderIsMoreLikelyToWin() {
        // Аня уже ведёт на 3 балла, остался один матч, где они загадали разное
        List<StandingsCalculator.FinishedMatch> fixed =
                List.of(new StandingsCalculator.FinishedMatch(1, 2, 1));
        List<StandingsCalculator.Guess> guesses = List.of(
                guess(10, 1, 2, 1), guess(20, 1, 0, 3),
                guess(10, 2, 1, 0), guess(20, 2, 0, 1));
        RoundChances.Pending last = new RoundChances.Pending(2, 1.4, 1.1, 0, 0);
        List<RoundDtos.Chance> chances = RoundChances.estimate(fixed, List.of(last), guesses,
                List.of(10L, 20L), TIES, Scoring.DEFAULT, Map.of(), Set.of(), false, 7);

        double anya = chances.get(0).win();
        double borya = chances.get(1).win();
        assertTrue(anya > 0.8, "лидер почти наверняка выигрывает: " + anya);
        assertTrue(borya < 0.2, "догоняющему нужен точный счёт: " + borya);
    }

    @Test
    void outOfCompetitionHasNoChancesAndFriendlyHasNoLoser() {
        List<StandingsCalculator.FinishedMatch> fixed =
                List.of(new StandingsCalculator.FinishedMatch(1, 1, 1));
        List<StandingsCalculator.Guess> guesses = List.of(
                guess(10, 1, 1, 1), guess(20, 1, 2, 0), guess(30, 1, 0, 2));
        List<RoundDtos.Chance> chances = RoundChances.estimate(fixed, List.of(), guesses,
                List.of(10L, 20L, 30L), TIES, Scoring.DEFAULT, Map.of(), Set.of(30L), true, 3);

        assertEquals(2, chances.size());
        assertNull(chances.get(0).lose());
    }

    @Test
    void liveMatchKeepsLittleTimeAtTheEnd() {
        assertEquals(1.0, RoundChances.remainingShare(0));
        assertEquals(0.5, RoundChances.remainingShare(50));
        assertEquals(0.03, RoundChances.remainingShare(130));
    }

    @Test
    void poissonAverageIsRight() {
        SplittableRandom random = new SplittableRandom(42);
        double sum = 0;
        for (int i = 0; i < 20000; i++) {
            sum += RoundChances.poisson(random, 1.5);
        }
        assertEquals(1.5, sum / 20000, 0.05);
    }
}
