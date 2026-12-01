package com.example.predictor.round;

/** Состояние тура (недели) для группы. */
public enum RoundStatus {
    /** Ни один матч ещё не начался. */
    UPCOMING,
    /** Хотя бы один матч начался, итоги ещё не подведены. */
    IN_PROGRESS,
    /** Итоги подведены и сохранены в историю. */
    FINISHED,
    /** Все матчи сыграны, но в группе никто не делал прогнозов: подводить нечего. */
    NO_PREDICTIONS;

    /**
     * allMatchesOver: все матчи тура сыграны или отменены.
     * groupHasPredictions: хоть кто-то в группе сохранил прогноз на этот тур.
     */
    public static RoundStatus of(boolean finalized, boolean started, boolean allMatchesOver,
                                 boolean groupHasPredictions) {
        return of(finalized, started, allMatchesOver, groupHasPredictions, false);
    }

    /**
     * cancelled: тур аннулирован — итогов у него нет и больше не будет, но матчи сыграны,
     * и место ему среди сыгранных. Иначе он уезжал обратно в текущие, как будто ещё идёт,
     * и найти его, чтобы вернуть в зачёт, было негде.
     */
    public static RoundStatus of(boolean finalized, boolean started, boolean allMatchesOver,
                                 boolean groupHasPredictions, boolean cancelled) {
        if (finalized || (cancelled && allMatchesOver)) {
            return FINISHED;
        }
        if (allMatchesOver && !groupHasPredictions) {
            return NO_PREDICTIONS;
        }
        return started ? IN_PROGRESS : UPCOMING;
    }
}
