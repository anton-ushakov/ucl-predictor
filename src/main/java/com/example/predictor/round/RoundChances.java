package com.example.predictor.round;

import com.example.predictor.domain.FootballMatch;
import com.example.predictor.domain.MatchStatus;
import com.example.predictor.domain.Tiebreaker;
import com.example.predictor.scoring.Scoring;
import com.example.predictor.standings.StandingsCalculator;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Шансы каждого участника выиграть тур и проиграть его — пока тур идёт.
 *
 * Как считаем. Несыгранные и идущие матчи тура много раз «доигрываются» случайно, и по
 * каждому такому исходу таблица тура строится ровно по правилам группы: те же баллы,
 * джокеры, показатели при равенстве, участники вне конкурса. Доля исходов, где участник
 * оказался победителем (проигравшим), и есть его шанс.
 *
 * Откуда сила команд. Коэффициентов букмекеров у нас нет, поэтому ожидаемые голы матча
 * берём из прогнозов самих участников: среднее загаданное число голов каждой команды,
 * слегка притянутое к обычному для футбола (1,45 у хозяев и 1,15 у гостей), чтобы один
 * лихой прогноз 5:0 не делал матч разгромом. Голы — по Пуассону. Идущий матч
 * доигрывается от текущего счёта: ожидаемые голы урезаются по оставшемуся времени.
 */
final class RoundChances {

    static final int SIMULATIONS = 5000;
    static final double DEFAULT_HOME = 1.45;
    static final double DEFAULT_AWAY = 1.15;
    /** Сколько «воображаемых» средних прогнозов добавляем к настоящим. */
    static final double PRIOR = 2.0;

    /** Несыгранный матч: ожидаемые голы до конца и счёт, от которого доигрываем. */
    record Pending(long matchId, double homeRate, double awayRate, int startHome, int startAway) {
    }

    private RoundChances() {
    }

    /**
     * Матч, который ещё не сыгран (или идёт), — в доигрывание.
     *
     * @param guesses прогнозы всех участников на этот матч
     */
    static Pending pending(FootballMatch m, Collection<StandingsCalculator.Guess> guesses, Instant now) {
        double sumHome = 0;
        double sumAway = 0;
        int n = 0;
        for (StandingsCalculator.Guess g : guesses) {
            sumHome += g.homeGoals();
            sumAway += g.awayGoals();
            n++;
        }
        double home = (sumHome + PRIOR * DEFAULT_HOME) / (n + PRIOR);
        double away = (sumAway + PRIOR * DEFAULT_AWAY) / (n + PRIOR);

        boolean live = m.getStatus() == MatchStatus.LIVE
                && m.getLiveHome() != null && m.getLiveAway() != null;
        if (!live || m.getKickoffAt() == null) {
            return new Pending(m.getId(), home, away, 0, 0);
        }
        double left = remainingShare(Duration.between(m.getKickoffAt(), now).toMinutes());
        return new Pending(m.getId(), home * left, away * left, m.getLiveHome(), m.getLiveAway());
    }

    /**
     * Какая доля матча ещё впереди. Точной минуты источник не даёт, поэтому считаем по
     * часам: первый тайм, перерыв минут 15–17, второй тайм. Немного оставляем всегда —
     * добавленное время.
     */
    static double remainingShare(long minutesSinceKickoff) {
        long played;
        if (minutesSinceKickoff <= 45) {
            played = Math.max(0, minutesSinceKickoff);
        } else if (minutesSinceKickoff <= 62) {
            played = 45;
        } else {
            played = Math.min(90, minutesSinceKickoff - 17);
        }
        return Math.max(0.03, (90 - played) / 90.0);
    }

    /**
     * Шансы участников. Тех, кто вне конкурса, в ответе нет: шаурма их не касается.
     * В товарищеском туре проигравшего нет — lose = null.
     */
    static List<RoundDtos.Chance> estimate(List<StandingsCalculator.FinishedMatch> fixed,
                                           List<Pending> pending,
                                           Collection<StandingsCalculator.Guess> guesses,
                                           Collection<Long> participants,
                                           List<Tiebreaker> tiebreakers, Scoring scoring,
                                           Map<Long, Long> jokers, Set<Long> outOfCompetition,
                                           boolean friendly, long seed) {
        if (participants.isEmpty()) {
            return List.of();
        }
        int runs = pending.isEmpty() ? 1 : SIMULATIONS;
        SplittableRandom random = new SplittableRandom(seed);
        Map<Long, Integer> wins = new HashMap<>();
        Map<Long, Integer> losses = new HashMap<>();
        List<StandingsCalculator.FinishedMatch> all = new ArrayList<>(fixed.size() + pending.size());
        for (int run = 0; run < runs; run++) {
            all.clear();
            all.addAll(fixed);
            for (Pending p : pending) {
                all.add(new StandingsCalculator.FinishedMatch(p.matchId(),
                        p.startHome() + poisson(random, p.homeRate()),
                        p.startAway() + poisson(random, p.awayRate())));
            }
            for (StandingsCalculator.Row r : StandingsCalculator.calculate(participants, all, guesses,
                    tiebreakers, scoring, jokers, outOfCompetition)) {
                if (r.winner()) {
                    wins.merge(r.userId(), 1, Integer::sum);
                }
                if (r.loser()) {
                    losses.merge(r.userId(), 1, Integer::sum);
                }
            }
        }
        List<RoundDtos.Chance> out = new ArrayList<>();
        for (Long userId : participants) {
            if (outOfCompetition.contains(userId)) {
                continue;
            }
            double win = wins.getOrDefault(userId, 0) / (double) runs;
            Double lose = friendly ? null : losses.getOrDefault(userId, 0) / (double) runs;
            out.add(new RoundDtos.Chance(userId, win, lose));
        }
        return out;
    }

    /** Случайное число голов по Пуассону (способ Кнута: для футбольных чисел быстро). */
    static int poisson(SplittableRandom random, double rate) {
        if (rate <= 0) {
            return 0;
        }
        double limit = Math.exp(-rate);
        double product = random.nextDouble();
        int k = 0;
        while (product > limit) {
            k++;
            product *= random.nextDouble();
        }
        return k;
    }
}
