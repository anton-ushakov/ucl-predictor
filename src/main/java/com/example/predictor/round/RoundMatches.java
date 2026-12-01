package com.example.predictor.round;

import com.example.predictor.domain.FootballMatch;
import com.example.predictor.domain.RoundMatch;
import com.example.predictor.repository.MatchRepository;
import com.example.predictor.repository.RoundMatchRepository;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Матчи тура — это те, которые владелец группы отобрал сам. Раньше в тур попадали все матчи
 * недели, теперь состав тура у каждой группы свой, и весь остальной код спрашивает его здесь.
 */
@Service
public class RoundMatches {

    private static final Comparator<FootballMatch> ORDER =
            Comparator.comparing(FootballMatch::getKickoffAt).thenComparing(FootballMatch::getId);

    private final RoundMatchRepository selection;
    private final MatchRepository matches;

    public RoundMatches(RoundMatchRepository selection, MatchRepository matches) {
        this.selection = selection;
        this.matches = matches;
    }

    /** Номера аннулированных матчей тура: они видны, но в баллы не идут. */
    public java.util.Set<Long> cancelledIn(Long groupId, LocalDate week) {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        for (RoundMatch rm : selection.findByGroupIdAndRoundWeek(groupId, week)) {
            if (rm.isCancelled()) {
                ids.add(rm.getMatchId());
            }
        }
        return ids;
    }

    /** Номера аннулированных матчей за промежуток недель: для списка туров разом. */
    public java.util.Set<Long> cancelledInRange(Long groupId, LocalDate from, LocalDate to) {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        for (RoundMatch rm : selection.findByGroupIdAndRoundWeekBetween(groupId, from, to)) {
            if (rm.isCancelled()) {
                ids.add(rm.getMatchId());
            }
        }
        return ids;
    }

    /** Матчи тура, которые идут в зачёт: без аннулированных. */
    public List<FootballMatch> countingIn(Long groupId, LocalDate week) {
        java.util.Set<Long> cancelled = cancelledIn(groupId, week);
        if (cancelled.isEmpty()) {
            return forRound(groupId, week);
        }
        List<FootballMatch> all = new ArrayList<>(forRound(groupId, week));
        all.removeIf(m -> cancelled.contains(m.getId()));
        return all;
    }

    /** Матчи тура группы в порядке начала. Пусто, если владелец ещё ничего не отобрал. */
    public List<FootballMatch> forRound(Long groupId, LocalDate week) {
        List<Long> ids = new ArrayList<>();
        for (RoundMatch rm : selection.findByGroupIdAndRoundWeek(groupId, week)) {
            ids.add(rm.getMatchId());
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        List<FootballMatch> list = new ArrayList<>(matches.findAllById(ids));
        list.sort(ORDER);
        return list;
    }

    /**
     * Матчи туров за промежуток одним списком, без аннулированных.
     *
     * Этим списком живут напоминания и дела: звать сделать прогноз на матч, который уже
     * ничего не решает (а большинству участников и не виден), незачем.
     */
    public List<FootballMatch> countingFlat(Long groupId, LocalDate from, LocalDate to) {
        java.util.Set<Long> cancelled = cancelledInRange(groupId, from, to);
        List<FootballMatch> all = forRangeFlat(groupId, from, to);
        if (cancelled.isEmpty()) {
            return all;
        }
        List<FootballMatch> counting = new ArrayList<>(all);
        counting.removeIf(m -> cancelled.contains(m.getId()));
        return counting;
    }

    /** Матчи туров за промежуток недель, сгруппированные по неделе (недели по возрастанию). */
    public Map<LocalDate, List<FootballMatch>> forRange(Long groupId, LocalDate from, LocalDate to) {
        List<RoundMatch> rows = selection.findByGroupIdAndRoundWeekBetween(groupId, from, to);
        if (rows.isEmpty()) {
            return Map.of();
        }
        Map<Long, LocalDate> weekOfMatch = new LinkedHashMap<>();
        for (RoundMatch rm : rows) {
            weekOfMatch.put(rm.getMatchId(), rm.getRoundWeek());
        }
        List<FootballMatch> all = new ArrayList<>(matches.findAllById(weekOfMatch.keySet()));
        all.sort(ORDER);

        Map<LocalDate, List<FootballMatch>> byWeek = new java.util.TreeMap<>();
        for (FootballMatch m : all) {
            byWeek.computeIfAbsent(weekOfMatch.get(m.getId()), k -> new ArrayList<>()).add(m);
        }
        return byWeek;
    }

    /** То же, что forRange, но одним списком в порядке начала матчей. */
    public List<FootballMatch> forRangeFlat(Long groupId, LocalDate from, LocalDate to) {
        List<FootballMatch> all = new ArrayList<>();
        for (List<FootballMatch> week : forRange(groupId, from, to).values()) {
            all.addAll(week);
        }
        all.sort(ORDER);
        return all;
    }

    /**
     * Какому туру принадлежит матч: id матча → ключ тура. В неделе туров может быть
     * несколько, поэтому неделя самого матча ответом больше не служит.
     */
    public Map<Long, LocalDate> roundKeys(Long groupId, LocalDate from, LocalDate to) {
        Map<Long, LocalDate> keys = new LinkedHashMap<>();
        for (RoundMatch rm : selection.findByGroupIdAndRoundWeekBetween(groupId, from, to)) {
            keys.put(rm.getMatchId(), rm.getRoundWeek());
        }
        return keys;
    }

    /** Недели, в которых у группы есть отобранные матчи, от новых к старым. */
    public List<LocalDate> weeks(Long groupId) {
        return selection.findWeeks(groupId);
    }
}
