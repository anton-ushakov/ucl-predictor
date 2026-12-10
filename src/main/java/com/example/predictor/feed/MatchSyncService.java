package com.example.predictor.feed;

import com.example.predictor.common.AppTime;
import com.example.predictor.domain.Competition;
import com.example.predictor.domain.FootballMatch;
import com.example.predictor.repository.CompetitionRepository;
import com.example.predictor.repository.MatchRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Обновляет матчи в нашей базе по данным football-data.org.
 *
 * Турниров несколько, а бесплатный тариф разрешает 10 запросов в минуту, поэтому турниры
 * опрашиваются по одному с паузой между запросами. Каждый турнир сохраняется в своей транзакции:
 * сбой в одном не отменяет остальные.
 */
@Service
public class MatchSyncService {

    private static final Logger log = LoggerFactory.getLogger(MatchSyncService.class);

    /**
     * Сколько недель назад ещё обновляем матчи. Счёт правят и спустя время: отменённый гол,
     * техническое поражение по жалобе соперника. Запрос к источнику один на турнир при любом
     * окне, поэтому широкое окно почти ничего не стоит — тяжелее только ответ.
     */
    private static final int WEEKS_BACK = 10;

    /**
     * changed — матчи, у которых источник поправил уже записанный счёт. По таким турам
     * итоги нужно пересчитать.
     */
    public record Result(int competitions, int fetched, int created, int updated, int skipped,
                         List<Long> changed) {

        Result plus(Result one) {
            List<Long> all = new ArrayList<>(this.changed);
            all.addAll(one.changed());
            return new Result(this.competitions + 1, this.fetched + one.fetched(),
                    this.created + one.created(), this.updated + one.updated(),
                    this.skipped + one.skipped(), all);
        }
    }

    private static final Result NOTHING = new Result(0, 0, 0, 0, 0, List.of());

    private final FootballDataClient client;
    private final MatchRepository matches;
    private final CompetitionRepository competitions;
    private final AppTime time;
    private final TransactionTemplate tx;
    private final Duration pause;

    /** Турниры, недоступные на нашем тарифе: до перезапуска их не спрашиваем. */
    private final Set<String> unavailable = ConcurrentHashMap.newKeySet();

    public MatchSyncService(FootballDataClient client, MatchRepository matches,
                            CompetitionRepository competitions, AppTime time,
                            PlatformTransactionManager transactionManager,
                            @Value("${app.football-data.request-pause:PT7S}") Duration pause) {
        this.client = client;
        this.matches = matches;
        this.competitions = competitions;
        this.time = time;
        this.tx = new TransactionTemplate(transactionManager);
        this.pause = pause;
    }

    /**
     * Матчи турниров, в которых прямо сейчас играют. Раз в полчаса для игрового вечера
     * слишком редко: матч кончился, а счёта ещё двадцать минут нет. Поэтому пока идёт хоть
     * один матч, спрашиваем только его турниры и только за пару дней вокруг сегодняшнего —
     * это один запрос на турнир, и лимит от такого не страдает.
     */
    public Result syncPlaying() {
        Instant now = Instant.now();
        // окно назад: матч давно начался, но итог от источника может опоздать
        Instant from = now.minus(Duration.ofHours(5));
        List<FootballMatch> single = matches.findPlayingFromSource(MatchSource.FOOTBALL_DATA, from, now);
        if (!single.isEmpty()) {
            // Идущие матчи — поштучно: так свежее. Самые ранние первыми: они ближе к концу.
            // Больше MAX_SINGLE за заход не спрашиваем, чтобы уложиться в лимит запросов,
            // остальные (редкий случай) догонит список турнира ниже.
            Result byOne = syncSingles(single.subList(0, Math.min(MAX_SINGLE, single.size())));
            if (single.size() <= MAX_SINGLE) {
                return byOne;
            }
            Map<Long, Competition> rest = new LinkedHashMap<>();
            for (FootballMatch m : single.subList(MAX_SINGLE, single.size())) {
                if (m.getCompetition() != null) {
                    rest.putIfAbsent(m.getCompetition().getId(), m.getCompetition());
                }
            }
            LocalDate today = LocalDate.now(time.zone());
            sleep();
            Result tail = syncAll(rest.values(), today.minusDays(1), today.plusDays(1));
            List<Long> changed = new ArrayList<>(byOne.changed());
            changed.addAll(tail.changed());
            return new Result(byOne.competitions() + tail.competitions(),
                    byOne.fetched() + tail.fetched(), byOne.created() + tail.created(),
                    byOne.updated() + tail.updated(), byOne.skipped() + tail.skipped(), changed);
        }
        List<Long> playing = matches.findCompetitionsPlaying(from, now);
        if (playing.isEmpty()) {
            return NOTHING;
        }
        LocalDate today = LocalDate.now(time.zone());
        return syncAll(competitions.findAllById(playing), today.minusDays(1), today.plusDays(1));
    }

    /** Обновляет матчи всех включённых турниров, которые загружаются автоматически. */
    public Result sync() {
        LocalDate from = time.currentWeek().minusWeeks(WEEKS_BACK);
        LocalDate to = time.lastPredictableWeek().plusDays(6);
        return syncAll(competitions
                .findBySourceAndSyncedTrueAndEnabledTrueOrderBySortOrderAsc(MatchSource.FOOTBALL_DATA),
                from, to);
    }

    private Result syncAll(Iterable<Competition> list, LocalDate from, LocalDate to) {
        Result total = NOTHING;
        boolean first = true;
        for (Competition competition : list) {
            String code = competition.getCode();
            if (code == null || code.isBlank() || unavailable.contains(code)) {
                continue;
            }
            if (!first) {
                sleep();
            }
            first = false;
            try {
                Result one = syncCompetition(competition, from, to);
                total = total.plus(one);
                log.debug("{}: получено {}, создано {}, обновлено {}, пропущено {}",
                        code, one.fetched(), one.created(), one.updated(), one.skipped());
            } catch (FootballDataClient.ForbiddenException e) {
                unavailable.add(code);
                log.warn("{}: турнир недоступен на текущем тарифе, больше не запрашиваем", code);
            } catch (FootballDataClient.RateLimitException e) {
                log.warn("Лимит запросов к football-data.org исчерпан, остальные турниры обновим позже");
                break;
            } catch (RuntimeException e) {
                log.warn("{}: не удалось обновить матчи: {}", code, e.getMessage());
            }
        }
        return total;
    }

    /**
     * Переспрашивает источник о турнирах этих матчей за дни, когда они игрались.
     *
     * Нужно для матча, который сыграли давно: обычное обновление так далеко назад не
     * заглядывает, а счёт мог поменяться — по жалобе команды или решению дисциплинарного
     * комитета. Запросов уходит по одному на турнир, поэтому звать можно спокойно.
     */
    public Result refreshAround(Collection<FootballMatch> list) {
        if (list == null || list.isEmpty() || !client.isConfigured()) {
            return NOTHING;
        }
        Map<Long, Competition> byId = new LinkedHashMap<>();
        LocalDate from = null;
        LocalDate to = null;
        for (FootballMatch m : list) {
            if (m.getCompetition() == null || m.getKickoffAt() == null) {
                continue;
            }
            byId.putIfAbsent(m.getCompetition().getId(), m.getCompetition());
            LocalDate day = LocalDate.ofInstant(m.getKickoffAt(), time.zone());
            from = from == null || day.isBefore(from) ? day : from;
            to = to == null || day.isAfter(to) ? day : to;
        }
        if (byId.isEmpty()) {
            return NOTHING;
        }
        return syncAll(byId.values(), from.minusDays(1), to.plusDays(1));
    }

    /**
     * Сколько идущих матчей спрашиваем поштучно за один заход. С паузой между запросами
     * в 7 секунд это около минуты и не больше 9 запросов в минуту — лимит бесплатного
     * тарифа 10. В вечер Лиги чемпионов одновременно идёт до 8–9 матчей.
     */
    static final int MAX_SINGLE = 9;

    /** Идущие матчи по одному запросу на матч. */
    private Result syncSingles(List<FootballMatch> list) {
        Map<Long, Competition> comps = new LinkedHashMap<>();
        Map<Long, Map<Long, FeedMapper.Mapped>> byCompetition = new LinkedHashMap<>();
        int fetched = 0;
        boolean first = true;
        for (FootballMatch match : list) {
            if (match.getCompetition() == null || match.getExternalId() == null) {
                continue;
            }
            if (!first) {
                sleep();
            }
            first = false;
            FeedDtos.Match feed;
            try {
                feed = client.fetchMatch(match.getExternalId());
            } catch (FootballDataClient.RateLimitException e) {
                log.warn("football-data: лимит запросов, остальные матчи — в следующий заход");
                break;
            } catch (RuntimeException e) {
                log.warn("Матч {}: не удалось обновить: {}", match.getId(), e.getMessage());
                continue;
            }
            if (feed == null) {
                continue;
            }
            fetched++;
            Competition c = match.getCompetition();
            comps.putIfAbsent(c.getId(), c);
            FeedMapper.map(feed, time.zone()).ifPresent(x -> byCompetition
                    .computeIfAbsent(c.getId(), k -> new LinkedHashMap<>())
                    .put(x.externalId(), x));
        }
        Result total = new Result(0, 0, 0, 0, 0, List.of());
        for (Map.Entry<Long, Map<Long, FeedMapper.Mapped>> e : byCompetition.entrySet()) {
            total = total.plus(save(comps.get(e.getKey()), e.getValue(), 0));
        }
        return new Result(total.competitions(), fetched, total.created(), total.updated(),
                total.skipped(), total.changed());
    }

    private Result syncCompetition(Competition competition, LocalDate from, LocalDate to) {
        FeedDtos.Response response = client.fetchMatches(competition.getCode(), from, to);
        List<FeedDtos.Match> feed = response == null || response.matches() == null
                ? List.of() : response.matches();

        Map<Long, FeedMapper.Mapped> mapped = new LinkedHashMap<>();
        for (FeedDtos.Match m : feed) {
            FeedMapper.map(m, time.zone()).ifPresent(x -> mapped.put(x.externalId(), x));
        }
        return save(competition, mapped, feed.size());
    }

    /** Записывает разобранные матчи турнира: новые создаёт, известные обновляет. */
    private Result save(Competition competition, Map<Long, FeedMapper.Mapped> mapped, int fetchedCount) {
        if (mapped.isEmpty()) {
            return new Result(1, fetchedCount, 0, 0, 0, List.of());
        }

        LocalDate windowFrom = time.currentWeek().minusWeeks(WEEKS_BACK);
        LocalDate windowTo = time.lastPredictableWeek();
        Long competitionId = competition.getId();

        List<Long> changed = new ArrayList<>();
        int[] counts = tx.execute(status -> {
            changed.clear();
            Map<Long, FootballMatch> existing = new HashMap<>();
            for (FootballMatch m : matches.findBySourceAndExternalIdIn(MatchSource.FOOTBALL_DATA,
                    new ArrayList<>(mapped.keySet()))) {
                existing.put(m.getExternalId(), m);
            }
            Competition ref = competitions.getReferenceById(competitionId);
            int created = 0;
            int updated = 0;
            int skipped = 0;
            for (FeedMapper.Mapped m : mapped.values()) {
                FootballMatch match = existing.get(m.externalId());
                if (match == null) {
                    // новые матчи берём только из рабочего окна: ближайшие недели
                    if (m.roundWeek().isBefore(windowFrom) || m.roundWeek().isAfter(windowTo)) {
                        skipped++;
                        continue;
                    }
                    match = new FootballMatch(m.externalId(), MatchSource.FOOTBALL_DATA);
                    match.setCompetition(ref);
                    created++;
                } else {
                    if (match.getCompetition() == null) {
                        match.setCompetition(ref);
                    }
                    updated++;
                }
                FeedMapper.Parts s = m.score();
                boolean scoreFixed = match.applyFeed(
                        m.homeTeam(), m.awayTeam(), m.homeCrest(), m.awayCrest(),
                        m.kickoffAt(), m.roundWeek(), m.stage(), m.matchday(), m.status(),
                        s == null ? null : s.homeScore(), s == null ? null : s.awayScore(),
                        s == null ? null : s.extraHome(), s == null ? null : s.extraAway(),
                        s == null ? null : s.penHome(), s == null ? null : s.penAway(),
                        s == null ? null : s.duration(), Instant.now());
                match.applyTeamIds(m.homeTeamId(), m.awayTeamId());
                match.noteSettled(Instant.now(), scoreFixed);
                matches.save(match);
                if (scoreFixed) {
                    matches.flush();
                    changed.add(match.getId());
                    log.info("{}: источник поправил счёт матча {} — {}:{}", competition.getCode(),
                            match.getId(), match.getHomeScore(), match.getAwayScore());
                }
            }
            return new int[]{created, updated, skipped};
        });
        int[] c = counts == null ? new int[]{0, 0, 0} : counts;
        return new Result(1, fetchedCount, c[0], c[1], c[2], changed);
    }

    private void sleep() {
        if (pause.isZero() || pause.isNegative()) {
            return;
        }
        try {
            Thread.sleep(pause.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
