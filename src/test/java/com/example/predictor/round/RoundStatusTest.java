package com.example.predictor.round;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RoundStatusTest {

    @Test
    void notStartedYet() {
        assertEquals(RoundStatus.UPCOMING, RoundStatus.of(false, false, false, false));
        assertEquals(RoundStatus.UPCOMING, RoundStatus.of(false, false, false, true));
    }

    @Test
    void startedButNotFinalized() {
        assertEquals(RoundStatus.IN_PROGRESS, RoundStatus.of(false, true, false, true));
        // все матчи сыграны, прогнозы есть: итоги вот-вот подведут
        assertEquals(RoundStatus.IN_PROGRESS, RoundStatus.of(false, true, true, true));
    }

    @Test
    void allMatchesOverWithoutPredictionsIsNotInProgress() {
        assertEquals(RoundStatus.NO_PREDICTIONS, RoundStatus.of(false, true, true, false));
    }

    @Test
    void finalizedWins() {
        assertEquals(RoundStatus.FINISHED, RoundStatus.of(true, true, true, true));
        assertEquals(RoundStatus.FINISHED, RoundStatus.of(true, true, true, false));
    }

    @Test
    void cancelledRoundStaysAmongThePlayed() {
        // итоги у аннулированного тура сняты, но матчи сыграны: в текущие он не возвращается
        assertEquals(RoundStatus.FINISHED, RoundStatus.of(false, true, true, true, true));
        assertEquals(RoundStatus.FINISHED, RoundStatus.of(false, true, true, false, true));
    }

    @Test
    void cancelledRoundThatIsStillBeingPlayedStaysCurrent() {
        // матчи ещё идут: место тура — среди текущих, даже если он уже вне зачёта
        assertEquals(RoundStatus.IN_PROGRESS, RoundStatus.of(false, true, false, true, true));
        assertEquals(RoundStatus.UPCOMING, RoundStatus.of(false, false, false, true, true));
    }
}
