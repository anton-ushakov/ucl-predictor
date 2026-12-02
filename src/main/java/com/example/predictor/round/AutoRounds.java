package com.example.predictor.round;

import com.example.predictor.domain.Competition;
import com.example.predictor.domain.FootballMatch;
import com.example.predictor.domain.GroupRound;
import com.example.predictor.domain.MatchStatus;
import com.example.predictor.repository.GroupRoundRepository;
import com.example.predictor.repository.RoundMatchRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.ZoneId;
import org.springframework.stereotype.Service;

/**
 * Туры, которые группа не собирает руками: они появляются сами и знают, из чего собраны.
 *
 * Тур Лиги чемпионов идёт со вторника по четверг, тур Англии — с субботы по понедельник, и в
 * одну календарную неделю их попадает два разных. Поэтому тур группы повторяет тур турнира:
 * «Лига чемпионов» — пятый тур Лиги чемпионов целиком, «Топ-матчи» — подборка к очередному
 * туру чемпионатов. Чтобы второй раз найти тот же тур и дополнить его, а не завести рядом
 * ещё один, у тура есть пометка источника: «CL:5», «TOP:14».
 */
@Service
public class AutoRounds {

    private final GroupRoundRepository rounds;
    private final RoundMatchRepository selection;
    private final RoundMatches roundMatches;

    public AutoRounds(GroupRoundRepository rounds, RoundMatchRepository selection,
                      RoundMatches roundMatches) {
        this.rounds = rounds;
        this.selection = selection;
        this.roundMatches = roundMatches;
    }

    /**
     * Тур уже идёт: хотя бы один его матч начался.
     *
     * С этой минуты состав тура не меняется. Дописать матч в идущий тур нельзя: у одних
     * прогноз на него будет, у других его не было и быть не могло, и сравнивать такие
     * прогнозы нечестно. Новые матчи уходят в следующий тур.
     */
    public boolean started(Long groupId, LocalDate roundKey, Instant now) {
        for (FootballMatch m : roundMatches.forRound(groupId, roundKey)) {
            if (!m.getKickoffAt().isAfter(now)
                    || m.getStatus() == MatchStatus.LIVE
                    || m.getStatus() == MatchStatus.FINISHED) {
                return true;
            }
        }
        return false;
    }

    /** Пометка источника для тура турнира: «CL:5». Без номера тура — по стадии или дате. */
    public static String sourceKeyOf(Competition competition, FootballMatch match, ZoneId zone) {
        String code = competition == null || competition.getCode() == null
                ? "X" : competition.getCode();
        if (match.getMatchday() != null) {
            return code + ":" + match.getMatchday();
        }
        if (match.getStage() != null && !match.getStage().isBlank()) {
            return code + ":" + match.getStage();
        }
        // ни номера тура, ни стадии: кубковый матч — пусть тур будет на день матча
        return code + ":d" + LocalDate.ofInstant(match.getKickoffAt(), zone);
    }

    /**
     * Находит тур с такой пометкой или создаёт его. Название ставится только новому туру:
     * переименованный владельцем тур автосостав не перебивает.
     *
     * @param anchor желаемый день для ключа; если он занят, берётся следующий свободный
     */
    public GroupRound findOrCreate(Long groupId, String sourceKey, String title, LocalDate anchor,
                                   Long createdBy, Instant now) {
        GroupRound existing = rounds.findByGroupIdAndSourceKey(groupId, sourceKey).orElse(null);
        if (existing != null) {
            return existing;
        }
        LocalDate key = freeKey(groupId, anchor);
        return rounds.save(new GroupRound(groupId, key, title, false, now, createdBy, sourceKey));
    }

    /**
     * Тур подборки за эти же дни, даже если пометка у него другая.
     *
     * Пометка тура подборки складывается из первого чемпионата в нём, а состав туров
     * чемпионатов за неделю меняется: во вторник к английскому туру добавился итальянский,
     * начавшийся раньше, — и пометка стала другой. По ней тур не нашёлся, и на те же дни
     * завелась вторая карточка. Поэтому ищем ещё и по дню: тур подборки за эти дни может
     * быть только один.
     *
     * @param days насколько дней может разойтись день тура с желаемым
     */
    public GroupRound findOrCreateNear(Long groupId, String sourceKey, String prefix, String title,
                                       LocalDate anchor, int days, Long createdBy, Instant now) {
        GroupRound existing = rounds.findByGroupIdAndSourceKey(groupId, sourceKey).orElse(null);
        if (existing != null) {
            return existing;
        }
        // Если таких туров вдруг оказалось два (их и развело прежней пометкой), берём
        // тот, где матчей больше: в него и дособираем, а пустой остаётся удалить.
        GroupRound best = null;
        int bestMatches = -1;
        for (GroupRound round
                : rounds.findByGroupIdAndSourceKeyStartingWithOrderByRoundKeyAsc(groupId, prefix)) {
            long apart = Math.abs(ChronoUnit.DAYS.between(round.getRoundKey(), anchor));
            if (apart > days) {
                continue;
            }
            // Идущий тур соседним не считаем: его состав уже закрыт, и матчи следующих
            // дней должны завести новый тур, а не подсесть к начатому.
            if (started(groupId, round.getRoundKey(), now)) {
                continue;
            }
            int count = selection.findByGroupIdAndRoundWeek(groupId, round.getRoundKey()).size();
            if (count > bestMatches) {
                best = round;
                bestMatches = count;
            }
        }
        if (best != null) {
            return best;
        }
        return findOrCreate(groupId, sourceKey, title, anchor, createdBy, now);
    }

    /**
     * Свободный день для ключа. Ключ — служебная метка: важно лишь, чтобы он не совпал с
     * другим туром этой группы. Начинаем с дня первого матча — так ключи остаются
     * осмысленными, если однажды придётся смотреть в базу руками.
     */
    private LocalDate freeKey(Long groupId, LocalDate anchor) {
        LocalDate day = anchor;
        for (int i = 0; i < 400; i++) {
            if (!rounds.existsByGroupIdAndRoundKey(groupId, day)
                    && selection.findByGroupIdAndRoundWeek(groupId, day).isEmpty()) {
                return day;
            }
            day = day.plusDays(1);
        }
        throw new IllegalStateException("Не нашлось свободного дня для тура группы " + groupId);
    }
}
