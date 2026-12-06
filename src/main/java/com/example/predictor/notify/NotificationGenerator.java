package com.example.predictor.notify;

import com.example.predictor.common.AppTime;
import com.example.predictor.domain.FootballMatch;
import com.example.predictor.domain.FriendGroup;
import com.example.predictor.domain.GroupMember;
import com.example.predictor.domain.MatchStatus;
import com.example.predictor.domain.Notification;
import com.example.predictor.domain.NotificationSettings;
import com.example.predictor.domain.NotificationType;
import com.example.predictor.domain.Prediction;
import com.example.predictor.domain.RoundResult;
import com.example.predictor.domain.ScoreBasis;
import com.example.predictor.group.RulesService;
import com.example.predictor.group.RulesService.Rules;
import com.example.predictor.names.TeamNameMap;
import com.example.predictor.names.TeamNamesService;
import com.example.predictor.notify.NotificationTexts.Text;
import com.example.predictor.repository.FriendGroupRepository;
import com.example.predictor.repository.GroupMemberRepository;
import com.example.predictor.repository.NotificationRepository;
import com.example.predictor.repository.NotificationSettingsRepository;
import com.example.predictor.repository.PredictionRepository;
import com.example.predictor.domain.RoundMessage;
import com.example.predictor.repository.RoundResultRepository;
import com.example.predictor.scoring.Scoring;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Готовит оповещения: час до закрытия приёма, итог каждого матча, итоги дня и тура.
 * Запускается вместе с остальной фоновой работой. Одно и то же оповещение не присылается дважды:
 * за этим следит ключ dedup_key.
 *
 * <p>Чтобы при первом запуске не прислать гору старых оповещений, берём только свежие события:
 * матчи, начавшиеся за последние сутки, и туры, итоги которых подведены за последние сутки.
 */
@Service
public class NotificationGenerator {

    private static final Logger log = LoggerFactory.getLogger(NotificationGenerator.class);

    /** За сколько до закрытия приёма предупреждаем в последний раз. */
    static final Duration LOCK_WARNING = Duration.ofHours(1);

    /**
     * Раннее предупреждение: за три часа. Часа мало — человек в это время на работе, за
     * рулём или на тренировке, и матч, начавшийся раньше, чем он сел за прогноз, пропадает
     * безвозвратно. Три часа дают успеть, а два предупреждения вместо одного — не спам:
     * второе приходит, только если он так и не загадал.
     */
    static final Duration LOCK_EARLY = Duration.ofHours(3);

    /** Насколько старые события ещё интересны. */
    private static final Duration FRESH = Duration.ofHours(24);


    private final FriendGroupRepository groups;
    private final GroupMemberRepository members;
    private final com.example.predictor.round.RoundMatches roundMatches;
    private final TeamNamesService teamNames;
    private final PredictionRepository predictions;
    private final RoundResultRepository results;
    private final NotificationRepository notifications;
    private final NotificationSettingsRepository settings;
    private final RulesService rulesService;
    private final com.example.predictor.push.PushSender push;
    private final com.example.predictor.repository.MatchRepository matchRepository;
    private final AppTime time;

    private final com.example.predictor.repository.GroupRoundRepository groupRounds;

    public NotificationGenerator(FriendGroupRepository groups, GroupMemberRepository members,
                                 com.example.predictor.round.RoundMatches roundMatches,
                                 TeamNamesService teamNames,
                                 PredictionRepository predictions,
                                 RoundResultRepository results, NotificationRepository notifications,
                                 NotificationSettingsRepository settings, RulesService rulesService,
                                 com.example.predictor.push.PushSender push,
                                 com.example.predictor.repository.MatchRepository matchRepository,
                                 AppTime time,
                                 com.example.predictor.repository.GroupRoundRepository groupRounds) {
        this.groupRounds = groupRounds;
        this.matchRepository = matchRepository;
        this.groups = groups;
        this.members = members;
        this.roundMatches = roundMatches;
        this.teamNames = teamNames;
        this.predictions = predictions;
        this.results = results;
        this.notifications = notifications;
        this.settings = settings;
        this.rulesService = rulesService;
        this.push = push;
        this.time = time;
    }

    /** Готовит все оповещения. Возвращает, сколько создано. */
    @Transactional
    public int generate() {
        Instant now = Instant.now();
        List<FriendGroup> allGroups = groups.findAll();
        if (allGroups.isEmpty()) {
            return 0;
        }
        List<Notification> created = new ArrayList<>();
        for (FriendGroup group : allGroups) {
            List<GroupMember> memberList = open(members.findAllWithUser(group.getId()));
            if (memberList.isEmpty()) {
                continue;
            }
            Map<Long, NotificationSettings> wants = settingsOf(memberList);
            try {
                lockSoon(group, memberList, wants, now, created);
                lockEarly(group, memberList, wants, now, created);
                matchResults(group, memberList, wants, now, created);
                daySummaries(group, memberList, wants, now, created);
                roundSummaries(group, memberList, wants, now, created);
                roundSetup(group, memberList, now, created);
            } catch (RuntimeException e) {
                log.warn("Не удалось подготовить оповещения для группы {}: {}",
                        group.getId(), e.getMessage());
            }
        }
        List<Notification> fresh = withoutDuplicates(created);
        if (!fresh.isEmpty()) {
            notifications.saveAll(fresh);
            notifications.flush();
            log.info("Подготовлено оповещений: {}", fresh.size());
            push.push(fresh);
        }
        return fresh.size();
    }

    // ------------------------------------------------------------------ час до закрытия

    private void lockSoon(FriendGroup group, List<GroupMember> memberList,
                          Map<Long, NotificationSettings> wants, Instant now,
                          List<Notification> out) {
        lockWarning(group, memberList, wants, now, out, Duration.ZERO, LOCK_WARNING, "LOCK");
    }

    /**
     * Раннее предупреждение: матчи, приём на которые закроется через один-три часа.
     *
     * Окно начинается через час нарочно: иначе при первом же запуске человеку прилетели бы
     * оба предупреждения разом. Пометка у него своя, поэтому позже придёт и часовое — но
     * только тому, кто так и не загадал.
     */
    private void lockEarly(FriendGroup group, List<GroupMember> memberList,
                           Map<Long, NotificationSettings> wants, Instant now,
                           List<Notification> out) {
        lockWarning(group, memberList, wants, now, out, LOCK_WARNING, LOCK_EARLY, "LOCK3");
    }

    private void lockWarning(FriendGroup group, List<GroupMember> memberList,
                             Map<Long, NotificationSettings> wants, Instant now,
                             List<Notification> out, Duration after, Duration before,
                             String keyPrefix) {
        LocalDate from = time.currentWeek();
        LocalDate to = time.lastRoundKey();
        Instant since = now.plus(after);
        Instant until = now.plus(before);

        // матчи, приём на которые закроется в этом окне
        List<FootballMatch> soon = new ArrayList<>();
        Instant earliestLock = null;
        // матч принадлежит туру, а не неделе: в неделе туров может быть несколько
        Map<Long, LocalDate> keys = roundMatches.roundKeys(group.getId(), from, to);
        for (FootballMatch m : roundMatches.countingFlat(group.getId(), from, to)) {
            if (m.getStatus() != MatchStatus.SCHEDULED) {
                continue;
            }
            LocalDate roundKey = keys.getOrDefault(m.getId(), m.getRoundWeek());
            Instant lockAt = rulesService.rulesFor(group, roundKey).lockAt(m.getKickoffAt());
            if (lockAt.isAfter(since) && !lockAt.isAfter(until)) {
                soon.add(m);
                if (earliestLock == null || lockAt.isBefore(earliestLock)) {
                    earliestLock = lockAt;
                }
            }
        }
        if (soon.isEmpty()) {
            return;
        }

        Set<LocalDate> weeks = new HashSet<>();
        soon.forEach(m -> weeks.add(keys.getOrDefault(m.getId(), m.getRoundWeek())));
        // кто на какие матчи уже сохранил прогноз
        Map<Long, Set<Long>> predictedBy = new HashMap<>();
        for (LocalDate week : weeks) {
            for (Prediction p : predictions.findForRound(group.getId(), week)) {
                predictedBy.computeIfAbsent(p.getUser().getId(), k -> new HashSet<>())
                        .add(p.getMatch().getId());
            }
        }

        String key = keyPrefix + ":" + group.getId() + ":" + earliestLock.getEpochSecond();
        for (GroupMember gm : memberList) {
            Long userId = gm.getUser().getId();
            if (!wanted(wants, userId, NotificationType.LOCK_SOON)) {
                continue;
            }
            Set<Long> mine = predictedBy.getOrDefault(userId, Set.of());
            int left = (int) soon.stream().filter(m -> !mine.contains(m.getId())).count();
            if (left == 0) {
                continue; // всё уже сохранено, тревожить незачем
            }
            int total = soon.size();
            Text text = "LOCK".equals(keyPrefix)
                    ? NotificationTexts.lockSoon(group.getName(), left)
                    : NotificationTexts.lockEarly(group.getName(), left, total,
                            time.format(earliestLock));
            out.add(new Notification(userId, group.getId(), NotificationType.LOCK_SOON, key,
                    text.title(), text.body(),
                    keys.getOrDefault(soon.get(0).getId(), soon.get(0).getRoundWeek()), now));
        }
    }

    // ------------------------------------------------------------------ итог матча

    private void matchResults(FriendGroup group, List<GroupMember> memberList,
                              Map<Long, NotificationSettings> wants, Instant now,
                              List<Notification> out) {
        LocalDate from = time.currentWeek().minusWeeks(1);
        LocalDate to = time.currentWeek();
        Instant freshSince = now.minus(FRESH);

        TeamNameMap teamLabels = teamNames.mapFor(group);
        Map<LocalDate, List<Prediction>> byWeek = new HashMap<>();
        Map<Long, LocalDate> keys = roundMatches.roundKeys(group.getId(), from, to);
        for (FootballMatch m : roundMatches.countingFlat(group.getId(), from, to)) {
            if (!m.isFinished() || m.getKickoffAt().isBefore(freshSince)) {
                continue;
            }
            LocalDate roundKey = keys.getOrDefault(m.getId(), m.getRoundWeek());
            Rules rules = rulesService.rulesFor(group, roundKey);
            ScoreBasis basis = rules.scoreBasis();
            if (!m.missingParts(basis).isEmpty()) {
                continue; // ждём решения группы, какой счёт считать
            }
            List<Prediction> roundPredictions = byWeek.computeIfAbsent(roundKey,
                    week -> predictions.findForRound(group.getId(), week));

            Map<Long, Prediction> mine = new HashMap<>();
            for (Prediction p : roundPredictions) {
                if (p.getMatch().getId().equals(m.getId())) {
                    mine.put(p.getUser().getId(), p);
                }
            }
            int homeScore = m.scoreHome(basis);
            int awayScore = m.scoreAway(basis);
            String key = "MATCH:" + group.getId() + ":" + m.getId();

            for (GroupMember gm : memberList) {
                Long userId = gm.getUser().getId();
                if (!wanted(wants, userId, NotificationType.MATCH_FINISHED)) {
                    continue;
                }
                Prediction p = mine.get(userId);
                String guess = p == null ? null : p.getHomeGoals() + ":" + p.getAwayGoals();
                Integer points = p == null ? null
                        : rules.scoring().points(p.getHomeGoals(), p.getAwayGoals(),
                                homeScore, awayScore);
                Text text = NotificationTexts.matchFinished(group.getName(),
                        teamLabels.display(m.getHomeTeam()), teamLabels.display(m.getAwayTeam()),
                        homeScore, awayScore, guess, points);
                out.add(new Notification(userId, group.getId(), NotificationType.MATCH_FINISHED, key,
                        text.title(), text.body(), roundKey, now));
            }
        }
    }

    // ------------------------------------------------------------------ итоги дня

    private void daySummaries(FriendGroup group, List<GroupMember> memberList,
                              Map<Long, NotificationSettings> wants, Instant now,
                              List<Notification> out) {
        LocalDate from = time.currentWeek().minusWeeks(1);
        LocalDate to = time.currentWeek();
        Instant freshSince = now.minus(FRESH);

        // матчи по игровым дням (по времени группы), каждый день в своём туре
        Map<Long, LocalDate> keys = roundMatches.roundKeys(group.getId(), from, to);
        Map<String, List<FootballMatch>> byDay = new LinkedHashMap<>();
        Map<String, LocalDate> roundOfDay = new HashMap<>();
        for (FootballMatch m : roundMatches.countingFlat(group.getId(), from, to)) {
            LocalDate roundKey = keys.getOrDefault(m.getId(), m.getRoundWeek());
            LocalDate day = m.getKickoffAt().atZone(time.zone()).toLocalDate();
            String dayKey = roundKey + "/" + day;
            byDay.computeIfAbsent(dayKey, d -> new ArrayList<>()).add(m);
            roundOfDay.put(dayKey, roundKey);
        }

        for (Map.Entry<String, List<FootballMatch>> e : byDay.entrySet()) {
            List<FootballMatch> dayMatches = e.getValue();
            LocalDate day = dayMatches.get(0).getKickoffAt().atZone(time.zone()).toLocalDate();
            boolean over = dayMatches.stream().allMatch(m -> m.getStatus().isTerminal());
            boolean fresh = dayMatches.stream().anyMatch(m -> !m.getKickoffAt().isBefore(freshSince));
            if (!over || !fresh) {
                continue;
            }
            LocalDate week = roundOfDay.get(e.getKey());
            Rules dayRules = rulesService.rulesFor(group, week);
            ScoreBasis basis = dayRules.scoreBasis();
            Scoring scoring = dayRules.scoring();
            List<FootballMatch> counted = dayMatches.stream()
                    .filter(m -> m.isFinished() && m.missingParts(basis).isEmpty())
                    .toList();
            if (counted.isEmpty()) {
                continue;
            }

            // баллы за день по каждому участнику
            Map<Long, Integer> dayPoints = new HashMap<>();
            Map<Long, Integer> weekPoints = new HashMap<>();
            for (Prediction p : predictions.findForRound(group.getId(), week)) {
                FootballMatch m = p.getMatch();
                if (!m.isFinished() || !m.missingParts(basis).isEmpty()) {
                    continue;
                }
                int points = scoring.points(p.getHomeGoals(), p.getAwayGoals(),
                        m.scoreHome(basis), m.scoreAway(basis));
                weekPoints.merge(p.getUser().getId(), points, Integer::sum);
                if (counted.stream().anyMatch(c -> c.getId().equals(m.getId()))) {
                    dayPoints.merge(p.getUser().getId(), points, Integer::sum);
                }
            }
            if (weekPoints.isEmpty()) {
                continue; // прогнозов не было: подводить нечего
            }

            int best = weekPoints.values().stream().mapToInt(Integer::intValue).max().orElse(0);
            List<String> leaders = new ArrayList<>();
            for (GroupMember gm : memberList) {
                if (weekPoints.getOrDefault(gm.getUser().getId(), -1) == best) {
                    leaders.add(gm.getUser().getUsername());
                }
            }

            String key = "DAY:" + group.getId() + ":" + e.getKey();
            for (GroupMember gm : memberList) {
                Long userId = gm.getUser().getId();
                if (!wanted(wants, userId, NotificationType.SUMMARY)
                        || !weekPoints.containsKey(userId)) {
                    continue; // тем, кто не участвует в туре, итоги дня не шлём
                }
                Text text = NotificationTexts.daySummary(group.getName(), day,
                        dayPoints.getOrDefault(userId, 0), leaders, best);
                out.add(new Notification(userId, group.getId(), NotificationType.SUMMARY, key,
                        text.title(), text.body(), week, now));
            }
        }
    }

    // ------------------------------------------------------------------ итоги тура

    private void roundSummaries(FriendGroup group, List<GroupMember> memberList,
                                Map<Long, NotificationSettings> wants, Instant now,
                                List<Notification> out) {
        Instant freshSince = now.minus(FRESH);
        Map<LocalDate, List<RoundResult>> byWeek = new LinkedHashMap<>();
        for (RoundResult r : results.findByGroupIdOrderByRoundWeekDescPlaceAscUserIdAsc(group.getId())) {
            if (r.getFinalizedAt().isBefore(freshSince)) {
                continue;
            }
            byWeek.computeIfAbsent(r.getRoundWeek(), w -> new ArrayList<>()).add(r);
        }

        for (Map.Entry<LocalDate, List<RoundResult>> e : byWeek.entrySet()) {
            List<String> winners = new ArrayList<>();
            List<String> losers = new ArrayList<>();
            Map<Long, RoundResult> byUser = new HashMap<>();
            Map<Long, String> names = new HashMap<>();
            memberList.forEach(gm -> names.put(gm.getUser().getId(), gm.getUser().getUsername()));
            for (RoundResult r : e.getValue()) {
                byUser.put(r.getUserId(), r);
                String name = names.getOrDefault(r.getUserId(), "?");
                if (r.isWinner()) {
                    winners.add(name);
                }
                if (r.isLoser()) {
                    losers.add(name);
                }
            }

            boolean friendly = groupRounds.findByGroupIdAndRoundKey(group.getId(), e.getKey())
                    .map(com.example.predictor.domain.GroupRound::isFriendly).orElse(false);
            String key = "ROUND:" + group.getId() + ":" + e.getKey();
            for (GroupMember gm : memberList) {
                Long userId = gm.getUser().getId();
                if (!wanted(wants, userId, NotificationType.SUMMARY)) {
                    continue;
                }
                RoundResult mine = byUser.get(userId);
                Text text = mine == null
                        ? NotificationTexts.roundSummaryForNonParticipant(group.getName(), winners, losers,
                                friendly)
                        : NotificationTexts.roundSummary(group.getName(), mine.getPlace(),
                                mine.getPoints(), winners, losers, friendly);
                out.add(new Notification(userId, group.getId(), NotificationType.SUMMARY, key,
                        text.title(), text.body(), e.getKey(), now));
            }
        }
    }

    // ------------------------------------------------------------------ вспомогательное

    private Map<Long, NotificationSettings> settingsOf(List<GroupMember> memberList) {
        List<Long> ids = memberList.stream().map(gm -> gm.getUser().getId()).toList();
        Map<Long, NotificationSettings> map = new HashMap<>();
        for (NotificationSettings s : settings.findByUserIdIn(ids)) {
            map.put(s.getUserId(), s);
        }
        return map;
    }

    /** Если участник ничего не настраивал, присылаем все виды оповещений. */
    private static boolean wanted(Map<Long, NotificationSettings> wants, Long userId,
                                  NotificationType type) {
        NotificationSettings s = wants.get(userId);
        return s == null || s.wants(type);
    }

    /** Убирает те оповещения, которые уже были отправлены раньше. */
    private List<Notification> withoutDuplicates(List<Notification> candidates) {
        if (candidates.isEmpty()) {
            return candidates;
        }
        Set<Long> userIds = new HashSet<>();
        Set<String> keys = new HashSet<>();
        candidates.forEach(n -> {
            userIds.add(n.getUserId());
            keys.add(n.getDedupKey());
        });
        Set<String> existing = new HashSet<>();
        for (Notification n : notifications.findExisting(userIds, keys)) {
            existing.add(n.getUserId() + "|" + n.getDedupKey());
        }
        Set<String> seen = new HashSet<>();
        List<Notification> fresh = new ArrayList<>();
        for (Notification n : candidates) {
            String unique = n.getUserId() + "|" + n.getDedupKey();
            if (existing.contains(unique) || !seen.add(unique)) {
                continue;
            }
            fresh.add(n);
        }
        return fresh;
    }
    // ------------------------------------------------------------------ напоминание владельцу

    /** За сколько до первых игр недели напоминаем владельцу, что тур не собран. */
    private static final Duration SETUP_WARNING = Duration.ofHours(48);

    /**
     * Если на неделю не выбрано ни одного матча, а игры начнутся в ближайшие двое суток,
     * владелец группы получает напоминание: без выбора тура просто не будет.
     */
    private void roundSetup(FriendGroup group, List<GroupMember> memberList, Instant now,
                            List<Notification> out) {
        // напоминаем всем, кто может собрать тур: владельцу всегда, помощникам и остальным —
        // если группа им это разрешила
        List<Long> selectors = new ArrayList<>();
        for (GroupMember gm : memberList) {
            boolean owner = gm.getRole() == com.example.predictor.domain.GroupRole.OWNER;
            boolean allowed = switch (group.getMatchSelection()) {
                case OWNER -> owner;
                case HELPERS -> owner || gm.isHelper();
                case ANYONE -> true;
            };
            if (allowed) {
                selectors.add(gm.getUser().getId());
            }
        }
        if (selectors.isEmpty()) {
            return;
        }
        LocalDate last = time.lastPredictableWeek();
        for (LocalDate week = time.currentWeek(); !week.isAfter(last) && !week.isAfter(
                time.currentWeek().plusWeeks(1)); week = week.plusWeeks(1)) {
            if (!roundMatches.forRound(group.getId(), week).isEmpty()) {
                continue;
            }
            long soon = matchRepository.countUpcoming(week, MatchStatus.SCHEDULED, now,
                    now.plus(SETUP_WARNING));
            if (soon == 0) {
                continue;
            }
            Text text = NotificationTexts.roundSetup(group.getName(), week);
            for (Long userId : selectors) {
                out.add(new Notification(userId, group.getId(), NotificationType.ROUND_SETUP,
                        "setup:" + group.getId() + ":" + week, text.title(), text.body(), week, now));
            }
        }
    }


    /** Без тех, кому закрыли доступ: оповещения им не нужны и не дойдут. */
    private static List<GroupMember> open(List<GroupMember> memberList) {
        List<GroupMember> list = new java.util.ArrayList<>(memberList.size());
        for (GroupMember gm : memberList) {
            if (!gm.getUser().isBlocked()) {
                list.add(gm);
            }
        }
        return list;
    }
}
