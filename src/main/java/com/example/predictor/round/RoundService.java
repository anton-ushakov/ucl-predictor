package com.example.predictor.round;

import com.example.predictor.common.AppTime;
import com.example.predictor.domain.AppUser;
import com.example.predictor.domain.FootballMatch;
import com.example.predictor.domain.FriendGroup;
import com.example.predictor.domain.GroupMember;
import com.example.predictor.domain.MatchStatus;
import com.example.predictor.domain.Prediction;
import com.example.predictor.domain.RoundResult;
import com.example.predictor.domain.ScoreBasis;
import com.example.predictor.domain.SubmissionMode;
import com.example.predictor.group.GroupAccess;
import com.example.predictor.group.GroupAccess.Membership;
import com.example.predictor.group.RulesService;
import com.example.predictor.group.RulesService.Rules;
import com.example.predictor.common.UserLabel;
import com.example.predictor.names.TeamNameMap;
import com.example.predictor.names.TeamNamesService;
import com.example.predictor.repository.AppUserRepository;
import com.example.predictor.repository.GroupMemberRepository;
import com.example.predictor.repository.PredictionRepository;
import com.example.predictor.repository.RoundResultRepository;
import com.example.predictor.round.RoundDtos.*;
import com.example.predictor.round.SubmissionValidator.SubmissionException;
import com.example.predictor.scoring.Scoring;
import com.example.predictor.standings.StandingsCalculator;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Туры (недели): список, экран тура с прогнозами и сохранение прогнозов. */
@Service
public class RoundService {

    private static final String SUBMIT_WARNING =
            "После сохранения прогнозы изменить нельзя: ни вам, ни владельцу группы.";

    /** Текст для окна подтверждения: напоминает и про необратимость, и про режим сдачи. */
    static String submitWarning(SubmissionMode mode) {
        return SUBMIT_WARNING + " " + switch (mode) {
            case WHOLE_ROUND -> "Прогнозы сдаются на весь тур сразу.";
            case BY_DAY -> "Игровой день сдаётся целиком.";
            case FREE -> "Матчи можно сохранять по одному.";
        } + " Сохранить?";
    }

    /** Прошедшие туры идут после будущих: сдвиг больше любого расстояния в днях. */
    private static final long PAST_OFFSET = 1_000_000L;

    private final GroupAccess access;
    private final RulesService rulesService;
    private final PredictionRepository predictions;
    private final RoundResultRepository results;
    private final GroupMemberRepository members;
    private final AppUserRepository users;
    private final AppTime time;
    private final RoundHorizon horizon;
    private final ScoreDecisionService decisionService;
    private final RoundMatches roundMatches;
    private final TeamNamesService teamNames;
    private final JokerService jokerService;
    private final LeaderService leaderService;
    private final ExhibitionService exhibitionService;
    private final com.example.predictor.repository.GroupRoundRepository groupRounds;
    private final com.example.predictor.repository.StandingRowRepository standingRows;
    private final com.example.predictor.repository.HeadToHeadRepository headToHead;
    private final com.example.predictor.feed.TeamFormService teamForm;
    private final SeasonService seasons;
    private final com.example.predictor.repository.GroupSeasonRepository seasonRepository;

    public RoundService(GroupAccess access, RulesService rulesService,
                        PredictionRepository predictions, RoundResultRepository results,
                        GroupMemberRepository members, AppUserRepository users, AppTime time,
                        ScoreDecisionService decisionService, RoundMatches roundMatches,
                        JokerService jokerService, LeaderService leaderService,
                        ExhibitionService exhibitionService,
                        TeamNamesService teamNames,
                        com.example.predictor.repository.GroupRoundRepository groupRounds,
                        com.example.predictor.repository.StandingRowRepository standingRows,
                        com.example.predictor.repository.HeadToHeadRepository headToHead,
                        com.example.predictor.feed.TeamFormService teamForm,
                        SeasonService seasons,
                        com.example.predictor.repository.GroupSeasonRepository seasonRepository,
                        RoundHorizon horizon) {
        this.horizon = horizon;
        this.seasonRepository = seasonRepository;
        this.seasons = seasons;
        this.teamForm = teamForm;
        this.groupRounds = groupRounds;
        this.standingRows = standingRows;
        this.headToHead = headToHead;
        this.teamNames = teamNames;
        this.roundMatches = roundMatches;
        this.jokerService = jokerService;
        this.leaderService = leaderService;
        this.exhibitionService = exhibitionService;
        this.access = access;
        this.rulesService = rulesService;
        this.predictions = predictions;
        this.results = results;
        this.members = members;
        this.users = users;
        this.time = time;
        this.decisionService = decisionService;
    }

    // ------------------------------------------------------------------ список туров

    @Transactional(readOnly = true)
    public List<RoundSummary> rounds(AppUser user, Long groupId) {
        Membership ms = access.require(user, groupId);
        FriendGroup group = ms.group();
        // собирать тур может не каждый: без этого права кнопка выбора матчей не нужна
        boolean canSelect = GroupAccess.canSelectMatches(ms);
        // Сыгранные туры остаются в списке навсегда: в приложении они разложены по
        // сезонам, текущий открыт, прошлые — под кнопкой. Прятать их на сервере незачем.
        LocalDate from = LocalDate.of(2000, 1, 1);
        List<com.example.predictor.domain.GroupSeason> groupSeasons =
                seasonRepository.findByGroupIdOrderByStartWeekAsc(groupId);
        LocalDate to = time.lastPredictableWeek();
        // туры ищем по ключам: у второго тура недели ключ — день после понедельника
        LocalDate keysTo = time.lastRoundKey();

        // в тур входят только матчи, отобранные владельцем группы
        Map<LocalDate, List<FootballMatch>> byWeek = roundMatches.forRange(groupId, from, keysTo);
        Set<Long> mine = new HashSet<>(predictions.findMatchIdsOfUser(groupId, user.getId(), from, keysTo));
        Set<LocalDate> weeksWithPredictions =
                new HashSet<>(predictions.findWeeksWithPredictions(groupId, from, keysTo));
        Set<LocalDate> finalized = new HashSet<>(results.findFinalizedWeeks(groupId));
        Instant now = Instant.now();

        // кто на какие матчи уже сделал прогноз: по этому видно, все ли готовы к туру
        List<GroupMember> memberList = members.findAllWithUser(groupId);
        Map<Long, Set<Long>> matchesByUser = new HashMap<>();
        for (Object[] pair : predictions.findUserMatchPairs(groupId, from, keysTo)) {
            matchesByUser.computeIfAbsent((Long) pair[0], k -> new HashSet<>()).add((Long) pair[1]);
        }

        // названия и режим туров: их задают те, кто собирает состав
        Map<LocalDate, String> titles = new HashMap<>();
        Set<LocalDate> friendly = new HashSet<>();
        // аннулированные туры: в зачёт не идут, но из списка не исчезают
        Set<LocalDate> cancelled = new HashSet<>();
        for (com.example.predictor.domain.GroupRound round
                : groupRounds.findByGroupIdAndRoundKeyBetweenOrderByRoundKeyAsc(groupId, from,
                keysTo)) {
            titles.put(round.getRoundKey(), round.getTitle());
            if (round.isFriendly()) {
                friendly.add(round.getRoundKey());
            }
            if (round.isCancelled()) {
                cancelled.add(round.getRoundKey());
            }
        }

        // сколько человек выбрали тур вне конкурса: на карточке это видно сразу
        Map<LocalDate, Integer> outOfByRound = exhibitionService.chosenByRound(groupId);

        // кто выиграл сыгранные туры: в списке это видно сразу, без захода в тур
        Map<Long, String> memberNames = new HashMap<>();
        for (GroupMember gm : memberList) {
            memberNames.put(gm.getUser().getId(), UserLabel.of(gm.getUser()).username());
        }
        Map<LocalDate, List<String>> winners = new HashMap<>();
        for (RoundResult r : results.findByGroupIdOrderByRoundWeekDescPlaceAscUserIdAsc(groupId)) {
            if (r.isWinner()) {
                winners.computeIfAbsent(r.getRoundWeek(), k -> new ArrayList<>())
                        .add(memberNames.getOrDefault(r.getUserId(), "участник"));
            }
        }

        // Аннулированные матчи: в счёт тура они не идут никому. Остальным их и не видно,
        // а владельцу в самом туре видно, чтобы было что вернуть в зачёт.
        Set<Long> cancelledMatches = roundMatches.cancelledInRange(groupId, from, keysTo);

        // туры дальше недели участникам не показываем: состав ещё может перемениться
        boolean seesAll = horizon.seesAll(user, ms);
        List<RoundSummary> list = new ArrayList<>();
        for (Map.Entry<LocalDate, List<FootballMatch>> e : byWeek.entrySet()) {
            LocalDate week = e.getKey();
            if (!seesAll && !RoundHorizon.openToMembers(e.getValue(), now)) {
                continue;
            }
            Rules rules = rulesService.rulesFor(group, week);
            List<FootballMatch> counting = new ArrayList<>(e.getValue());
            counting.removeIf(m -> cancelledMatches.contains(m.getId()));
            int cancelledHere = e.getValue().size() - counting.size();
            int predicted = 0;
            int open = 0;
            boolean started = false;
            boolean allOver = true;
            // турниры тура: в одном туре их бывает несколько, поэтому список, а не один
            List<String> competitions = new ArrayList<>();
            for (FootballMatch m : counting) {
                String label = m.getCompetition() == null ? null
                        : m.getCompetition().getShortName();
                if (label != null && !label.isBlank() && !competitions.contains(label)) {
                    competitions.add(label);
                }
                if (!m.getStatus().isTerminal()) {
                    allOver = false;
                }
                boolean hasMine = mine.contains(m.getId());
                if (hasMine) {
                    predicted++;
                }
                boolean locked = RevealPolicy.locked(now, rules.lockAt(m.getKickoffAt()), m.getStatus());
                if (m.getStatus() == MatchStatus.SCHEDULED && !locked && !hasMine) {
                    open++;
                }
                if (!m.getKickoffAt().isAfter(now) || m.getStatus() == MatchStatus.LIVE
                        || m.getStatus() == MatchStatus.FINISHED) {
                    started = true;
                }
            }
            // участник готов к туру, если у него есть прогноз на каждый неотменённый матч
            Set<Long> playable = new HashSet<>();
            for (FootballMatch m : counting) {
                if (m.getStatus() != MatchStatus.CANCELLED && m.getStatus() != MatchStatus.POSTPONED) {
                    playable.add(m.getId());
                }
            }
            // Матчи, на которые приём ещё открыт: по ним и видно, остался ли у человека
            // ход. Матч, начавшийся до того, как он сел за прогноз, ему уже не сдать, и
            // держать его в «ещё не сделал» до конца тура незачем.
            Set<Long> openNow = new HashSet<>();
            for (FootballMatch m : counting) {
                if (playable.contains(m.getId())
                        && !RevealPolicy.locked(now, rules.lockAt(m.getKickoffAt()), m.getStatus())) {
                    openNow.add(m.getId());
                }
            }
            // Готов — тот, у кого прогноз есть и загадывать больше нечего: матч, успевший
            // начаться до того, как человек сел за прогноз, ему уже не сдать, и держать
            // его в «ещё не сделал» до конца тура незачем. Начал — у кого есть хоть один
            // прогноз: без этого числа тур, где половина состава добавилась позже,
            // выглядит как тур, к которому никто не притронулся.
            int ready = 0;
            int started2 = 0;
            for (GroupMember gm : memberList) {
                Set<Long> his = matchesByUser.get(gm.getUser().getId());
                if (his == null || playable.isEmpty()) {
                    continue;
                }
                boolean any = false;
                for (Long id : playable) {
                    if (his.contains(id)) {
                        any = true;
                        break;
                    }
                }
                if (!any) {
                    continue;
                }
                started2++;
                boolean hasMove = false;
                for (Long id : openNow) {
                    if (!his.contains(id)) {
                        hasMove = true;
                        break;
                    }
                }
                if (!hasMove) {
                    ready++;
                }
            }
            // даты тура — по матчам, которые в нём считаются; если аннулированы все,
            // показываем по всему составу, иначе у тура не было бы ни начала, ни конца
            List<FootballMatch> shown = counting.isEmpty() ? e.getValue() : counting;
            Instant lastKickoff = shown.get(shown.size() - 1).getKickoffAt();
            list.add(new RoundSummary(week,
                    RoundStatus.of(finalized.contains(week), started, allOver,
                            weeksWithPredictions.contains(week), cancelled.contains(week)),
                    counting.size(), predicted, open, shown.get(0).getKickoffAt(),
                    // состав тура ещё можно менять: тур не из прошлого и не дальше окна
                    !week.isBefore(time.currentWeek()) && !week.isAfter(to.plusDays(6)),
                    ready, memberList.size(), canSelect,
                    titles.get(week), lastKickoff,
                    friendly.contains(week), competitions, winnerOf(winners.get(week)),
                    Seasons.of(seasonDay(week, e.getValue().get(0).getKickoffAt()),
                            groupSeasons),
                    outOfByRound.getOrDefault(week, 0), started2,
                    cancelled.contains(week), ms.isOwner(),
                    // число аннулированных знает только владелец: остальным этих матчей нет
                    ms.isOwner() ? cancelledHere : 0,
                    RoundHorizon.openToMembers(e.getValue(), now)
                            ? null : RoundHorizon.opensAt(e.getValue())));
        }

        // Пустые туры показываются только тому, кто собирает состав: ему нужно место, куда
        // нажать, чтобы выбрать матчи. Остальным тур без матчей не говорит ничего — это ещё
        // не тур, а заготовка, и в списке он только мешает.
        //
        // Заготовка не нужна, если в этой неделе уже есть настоящий тур: топ-матчи заводят
        // туры с ключом по дню первого матча (2 декабря, 6 декабря), и пустая заготовка
        // на понедельник висела рядом с ними до конца недели, хотя выбирать в неё было уже
        // нечего. И не нужна аннулированная: аннулировать в пустом туре нечего, это значит
        // «не нужен», а вернуть в зачёт пустоту незачем.
        if (canSelect) {
            for (LocalDate week = time.currentWeek(); !week.isAfter(to); week = week.plusWeeks(1)) {
                boolean weekHasRound = false;
                for (LocalDate key : byWeek.keySet()) {
                    if (!key.isBefore(week) && !key.isAfter(week.plusDays(6))) {
                        weekHasRound = true;
                        break;
                    }
                }
                if (!byWeek.containsKey(week) && !weekHasRound && !cancelled.contains(week)) {
                    list.add(new RoundSummary(week, RoundStatus.UPCOMING, 0, 0, 0, null, true,
                            0, memberList.size(), canSelect, titles.get(week), null,
                            friendly.contains(week), List.of(), null,
                            Seasons.of(week, groupSeasons),
                            outOfByRound.getOrDefault(week, 0), 0,
                            cancelled.contains(week), ms.isOwner(), 0, null));
                }
            }
        }
        // Ближайший тур — сверху: сначала текущая неделя и будущие по возрастанию,
        // следом прошедшие, начиная с недавней. Раньше список шёл от дальнего будущего,
        // и тур, на который как раз делают прогнозы, уезжал за нижний край экрана.
        LocalDate current = time.currentWeek();
        list.sort(Comparator.comparingLong((RoundSummary r) -> distanceKey(r.week(), current)));
        return list;
    }

    /** По какому дню определяем сезон тура: по первому матчу, а если матчей нет — по ключу. */
    private LocalDate seasonDay(LocalDate key, java.time.Instant firstKickoff) {
        return firstKickoff == null ? key : LocalDate.ofInstant(firstKickoff, time.zone());
    }

    /** Победитель тура одной строкой: обычно один, но при равенстве баллов бывает и двое. */
    private static String winnerOf(List<String> names) {
        return names == null || names.isEmpty() ? null : String.join(", ", names);
    }

    /**
     * Расстояние тура от текущей недели для сортировки: будущее идёт по возрастанию,
     * прошедшее — следом, начиная с самого недавнего.
     */
    static long distanceKey(LocalDate week, LocalDate current) {
        long days = ChronoUnit.DAYS.between(current, week);
        return days >= 0 ? days : PAST_OFFSET - days;
    }

    // ------------------------------------------------------------------ экран тура

    @Transactional(readOnly = true)
    public RoundView view(AppUser user, Long groupId, LocalDate week) {
        Membership ms = access.require(user, groupId);
        FriendGroup group = ms.group();
        requireRoundKey(week);

        List<FootballMatch> weekMatches = roundMatches.forRound(groupId, week);
        if (weekMatches.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "В этом туре пока нет матчей: владелец группы ещё не выбрал их");
        }
        horizon.require(user, ms, weekMatches, Instant.now());

        // Аннулированные матчи в баллы не идут. Владельцу они остаются на экране с
        // пометкой — ему их возвращать в зачёт; остальным матча в туре просто нет, иначе
        // он звал бы сделать прогноз на то, что уже ничего не решает.
        Set<Long> cancelledMatches = roundMatches.cancelledIn(groupId, week);
        List<FootballMatch> countingMatches = new ArrayList<>(weekMatches);
        countingMatches.removeIf(m -> cancelledMatches.contains(m.getId()));
        if (!ms.isOwner() && !cancelledMatches.isEmpty() && !countingMatches.isEmpty()) {
            weekMatches = countingMatches;
        }

        Rules rules = rulesService.rulesFor(group, week);
        boolean frozen = rulesService.isFrozen(groupId, week);
        TeamNameMap teamLabels = teamNames.mapFor(group);
        List<GroupMember> memberList = members.findAllWithUser(groupId);
        Map<Long, UserLabel> names = new HashMap<>();
        // для блока голосования по спорному счёту хватит имени одной строкой
        Map<Long, String> plainNames = new HashMap<>();
        for (GroupMember gm : memberList) {
            UserLabel label = UserLabel.of(gm.getUser());
            names.put(gm.getUser().getId(), label);
            plainNames.put(gm.getUser().getId(), label.display());
        }

        // джокеры тура: userId → matchId. Баллы за этот матч считаются вдвойне
        Map<Long, Long> jokers = jokerService.forRound(groupId, week);
        // майки: жёлтая у лидера сезона, красная у победителя последнего тура
        LeaderService.Jerseys jerseys = leaderService.jerseys(groupId);

        List<Prediction> all = predictions.findForRound(groupId, week);
        Map<Long, List<Prediction>> byMatch = new HashMap<>();
        for (Prediction p : all) {
            byMatch.computeIfAbsent(p.getMatch().getId(), k -> new ArrayList<>()).add(p);
        }

        Long me = user.getId();
        Instant now = Instant.now();
        ScoreBasis basis = rules.scoreBasis();
        Set<Long> predictorIds = new HashSet<>();
        for (Prediction p : all) {
            predictorIds.add(p.getUser().getId());
        }
        Map<Long, ScoreDecisionService.Info> infos =
                decisionService.resolve(groupId, rules, weekMatches, memberList, predictorIds);
        int decisionsForMe = 0;
        // справки от источника: форма из турнирной таблицы и личные встречи
        Map<String, String> forms = formsOf(weekMatches);
        Map<Long, com.example.predictor.domain.MatchHeadToHead> h2h = new HashMap<>();
        for (com.example.predictor.domain.MatchHeadToHead row
                : headToHead.findByMatchIdIn(weekMatches.stream().map(FootballMatch::getId).toList())) {
            h2h.put(row.getMatchId(), row);
        }

        List<MatchView> views = new ArrayList<>();
        int open = 0;
        int liveMatches = 0;
        boolean started = false;
        boolean allOver = true;
        for (FootballMatch m : weekMatches) {
            boolean cancelledMatch = cancelledMatches.contains(m.getId());
            if (!m.getStatus().isTerminal() && !cancelledMatch) {
                allOver = false;
            }
            List<Prediction> forMatch = byMatch.getOrDefault(m.getId(), List.of());
            Prediction mine = null;
            for (Prediction p : forMatch) {
                if (p.getUser().getId().equals(me)) {
                    mine = p;
                }
            }
            Instant lockAt = rules.lockAt(m.getKickoffAt());
            boolean locked = RevealPolicy.locked(now, lockAt, m.getStatus());
            boolean isOpen = m.getStatus() == MatchStatus.SCHEDULED && !locked && mine == null
                    && !cancelledMatch;
            if (isOpen) {
                open++;
            }
            if (!m.getKickoffAt().isAfter(now) || m.getStatus() == MatchStatus.LIVE
                    || m.getStatus() == MatchStatus.FINISHED) {
                started = true;
            }
            ScoreDecisionService.Info info = infos.get(m.getId());
            boolean visible = RevealPolicy.othersVisible(rules.revealMode(), locked, mine != null);

            List<OtherPrediction> others = new ArrayList<>();
            if (visible) {
                List<Prediction> sorted = new ArrayList<>(forMatch);
                sorted.sort(Comparator.comparing(Prediction::getCreatedAt));
                for (Prediction p : sorted) {
                    if (!p.getUser().getId().equals(me)) {
                        UserLabel who = names.getOrDefault(p.getUser().getId(), UserLabel.UNKNOWN);
                        boolean hisJoker = m.getId().equals(jokers.get(p.getUser().getId()));
                        others.add(new OtherPrediction(p.getUser().getId(), who.username(), who.badge(),
                                p.getHomeGoals(), p.getAwayGoals(), p.getCreatedAt(),
                                pointsFor(m, p, info, rules.scoring(), hisJoker), hisJoker,
                                jerseys.leader(p.getUser().getId()),
                                jerseys.lastWinner(p.getUser().getId()),
                                p.getEnteredBy() == null ? null
                                        : names.getOrDefault(p.getEnteredBy(), UserLabel.UNKNOWN)
                                                .username()));
                    }
                }
            }
            MyPrediction myView = mine == null ? null : new MyPrediction(
                    mine.getHomeGoals(), mine.getAwayGoals(), mine.getCreatedAt(),
                    pointsFor(m, mine, info, rules.scoring(), m.getId().equals(jokers.get(me))));

            ScoreDetail detail = m.getHomeScore() == null ? null : new ScoreDetail(
                    m.getHomeScore(), m.getAwayScore(), m.getExtraHome(), m.getExtraAway(),
                    m.getPenHome(), m.getPenAway());
            ScoreDecisionView decision = decisionService.toView(info, me, ms.isOwner(), plainNames);
            if (decision != null && (decision.canPropose() || decision.canVote())) {
                decisionsForMe++;
            }
            boolean counted = info.kind().counted();
            if (m.getStatus() == MatchStatus.LIVE && m.getLiveHome() != null) {
                liveMatches++;
            }
            views.add(new MatchView(m.getId(), teamLabels.display(m.getHomeTeam()),
                    teamLabels.display(m.getAwayTeam()),
                    m.getCompetition() == null ? null : m.getCompetition().getCode(),
                    m.getCompetition() == null ? null : m.getCompetition().getShortName(),
                    m.getHomeCrest(), m.getAwayCrest(),
                    m.getKickoffAt(), lockAt,
                    StageLabels.of(m.getStage()), m.getMatchday(), m.getStatus(),
                    counted ? m.scoreHome(info.basis()) : null, counted ? m.scoreAway(info.basis()) : null,
                    m.getLiveHome(), m.getLiveAway(),
                    detail, summaryOf(forMatch, mine, visible), info.kind().name(), decision, isOpen, locked, forMatch.size(), memberList.size(), myView, visible, others,
                    forms.get(formKey(competitionId(m), m.getHomeTeam())),
                    forms.get(formKey(competitionId(m), m.getAwayTeam())),
                    headToHeadOf(h2h.get(m.getId())),
                    cancelledMatches.contains(m.getId())));
        }

        // кто играет вне конкурса: их баллы в таблице есть, а шаурма их не касается
        Set<Long> outOfCompetition = exhibitionService.of(groupId, week);


        // таблица тура: итоговая, если тур подведён, иначе предварительная по сыгранным матчам
        List<RoundResult> finalRows = results.findByGroupIdAndRoundWeekOrderByPlaceAscUserIdAsc(groupId, week);
        boolean finalized = !finalRows.isEmpty();
        List<StandingRow> standings = new ArrayList<>();
        // Чем разводили равные баллы: без этого двое проигравших выглядят поломкой, хотя
        // это просто совпали и баллы, и все показатели группы.
        List<TiebreakNotes.Score> scores = new ArrayList<>();
        if (finalized) {
            // показатели берём из сохранённых итогов: тур подведён по правилам своего времени
            for (RoundResult r : finalRows) {
                scores.add(new TiebreakNotes.Score(r.getUserId(), r.getPoints(),
                        r.getExactScores(), r.getGoalDiffHits(), r.getGoalError(),
                        r.getSubmittedAt()));
            }
            Map<Long, String> tiebreaks = TiebreakNotes.rowNotes(scores, rules.tiebreakers());
            for (RoundResult r : finalRows) {
                UserLabel who = names.getOrDefault(r.getUserId(), UserLabel.UNKNOWN);
                standings.add(new StandingRow(r.getUserId(), who.username(), who.badge(),
                        r.getPlace(), r.getPoints(), 0, r.getExactScores(), r.getOutcomeHits(),
                        r.getGoalDiffHits(), r.getGoalError(), r.isWinner(), r.isLoser(),
                        jerseys.leader(r.getUserId()), jerseys.lastWinner(r.getUserId()),
                        tiebreaks.get(r.getUserId()),
                        outOfCompetition.contains(r.getUserId())));
            }
        } else {
            standings = provisional(countingMatches, memberList, all, rules, names, infos, jokers,
                    jerseys, scores, outOfCompetition);
        }
        String tiebreakNote = TiebreakNotes.note(scores, rules.tiebreakers());

        boolean friendly = groupRounds.findByGroupIdAndRoundKey(groupId, week)
                .map(com.example.predictor.domain.GroupRound::isFriendly).orElse(false);
        if (friendly) {
            // В товарищеском туре победитель есть, а проигравшего нет: шаурму никто не
            // покупает, и последнее место не должно выглядеть долгом.
            List<StandingRow> plain = new ArrayList<>(standings.size());
            for (StandingRow r : standings) {
                plain.add(new StandingRow(r.userId(), r.username(), r.badge(), r.place(), r.points(),
                        r.livePoints(), r.exactScores(), r.outcomeHits(), r.goalDiffHits(),
                        r.goalError(), r.winner(), false, r.leader(), r.lastWinner(), r.tiebreak(),
                        r.outOfCompetition()));
            }
            standings = plain;
        }

        // в товарищеском туре победитель есть, а шаурмы нет: списки «кто кормит» пусты
        List<String> buyers = new ArrayList<>();
        List<String> receivers = new ArrayList<>();
        if (finalized && !friendly) {
            for (StandingRow r : standings) {
                if (r.loser()) {
                    buyers.add(r.username());
                }
                if (r.winner()) {
                    receivers.add(r.username());
                }
            }
        }

        // Кто не сделал ни одного прогноза на тур, в нём не участвует (это видно только в итоговой таблице).
        List<String> notParticipated = new ArrayList<>();
        if (finalized) {
            Set<Long> inTable = new HashSet<>();
            for (StandingRow r : standings) {
                inTable.add(r.userId());
            }
            for (GroupMember gm : memberList) {
                if (!inTable.contains(gm.getUser().getId())) {
                    notParticipated.add(gm.getUser().getUsername());
                }
            }
        }

        // Решение про шаурму меняется, пока тур открыт для прогнозов. После закрытия
        // видно, как идут матчи, и выйти из конкурса, поняв, что тур не задался, — то же
        // самое, что отказаться платить, проиграв.
        boolean roundOpen = false;
        for (FootballMatch m : countingMatches) {
            if (m.getKickoffAt() != null && now.isBefore(rules.lockAt(m.getKickoffAt()))) {
                roundOpen = true;
                break;
            }
        }
        boolean canChooseCompetition = !finalized && !friendly && roundOpen
                && !exhibitionService.alwaysOf(groupId).contains(me);

        List<String> outOfNames = new ArrayList<>();
        for (GroupMember gm : memberList) {
            if (outOfCompetition.contains(gm.getUser().getId())) {
                outOfNames.add(UserLabel.of(gm.getUser()).username());
            }
        }

        boolean canSubmit = open > 0 && !week.isAfter(time.lastRoundKey());
        // Шансы — только пока тур идёт и только тем, кому чужие прогнозы уже не секрет:
        // сдавшему свой (как и сами прогнозы, по RevealPolicy) или когда приём закрыт.
        boolean iPredicted = predictorIds.contains(me);
        boolean showChancesBase = !finalized && !standings.isEmpty() && (iPredicted || open == 0);
        java.util.Optional<com.example.predictor.domain.GroupRound> roundRow =
                groupRounds.findByGroupIdAndRoundKey(groupId, week);
        boolean roundCancelled = roundRow
                .map(com.example.predictor.domain.GroupRound::isCancelled).orElse(false);
        RoundStatus status =
                RoundStatus.of(finalized, started, allOver, !all.isEmpty(), roundCancelled);
        boolean showChances = showChancesBase && !roundCancelled;
        String note = roundCancelled
                ? "Тур аннулирован: баллы за него в зачёт сезона не идут, долгов по шаурме за него нет. "
                + "Прогнозы на месте, тур можно вернуть в зачёт в любой момент."
                : status == RoundStatus.NO_PREDICTIONS
                ? "Тур завершён. Никто из участников не делал прогнозов, поэтому итоги не подводились."
                : finalized
                ? "Тур завершён, итоги сохранены в историю. Кто не сделал ни одного прогноза, в туре не участвовал."
                : "Таблица предварительная: по сыгранным матчам, только участники, сделавшие прогнозы. "
                + "Победитель и проигравший определятся по окончании тура.";

        return new RoundView(week, status,
                new RulesDto(rules.lockMinutesBefore(),
                        rules.tiebreakers().stream().map(Enum::name).toList(), rules.revealMode(),
                        basis.extraTime(), basis.penalties(), basis.describe(),
                        rules.submissionMode(), rules.submissionMode().getDescription(),
                        rules.scoring().exactScorePoints(), rules.scoring().goalDiffPoints(),
                        rules.scoring().outcomePoints(), rules.scoring().describe(), frozen),
                views, canSubmit, open, submitWarning(rules.submissionMode()), finalized, standings, buyers, receivers,
                notParticipated, ScoreDecisionService.countPending(infos.values()), decisionsForMe, note,
                group.isJokerEnabled(), jokers.get(me), liveMatches,
                roundRow.map(com.example.predictor.domain.GroupRound::getTitle).orElse(null),
                weekMatches.get(0).getKickoffAt(),
                weekMatches.get(weekMatches.size() - 1).getKickoffAt(),
                friendly, tiebreakNote,
                // пересчёт нужен, только когда итоги уже подведены, и только владельцу
                finalized && ms.isOwner(),
                ms.isOwner(),
                roundCancelled,
                outOfCompetition.contains(me), canChooseCompetition, outOfNames,
                proxyMembers(memberList, me, countingMatches, cancelledMatches, byMatch, rules, now),
                ms.isOwner() ? whoSubmitted(memberList, countingMatches, byMatch, rules, now, true)
                        : List.of(),
                ms.isOwner() ? whoSubmitted(memberList, countingMatches, byMatch, rules, now, false)
                        : List.of(),
                showChances ? chances(week, countingMatches, infos, all, memberList, rules, jokers,
                        outOfCompetition, friendly, now) : List.of());
    }

    /**
     * Шансы участников выиграть и проиграть тур: несыгранные матчи «доигрываются» много раз
     * (подробно — в RoundChances). Считается по тем же правилам, что и итоги тура.
     */
    private List<Chance> chances(LocalDate week, List<FootballMatch> countingMatches,
                                 Map<Long, ScoreDecisionService.Info> infos, List<Prediction> all,
                                 List<GroupMember> memberList, Rules rules, Map<Long, Long> jokers,
                                 Set<Long> outOfCompetition, boolean friendly, Instant now) {
        List<StandingsCalculator.Guess> guesses = new ArrayList<>();
        Map<Long, List<StandingsCalculator.Guess>> byMatchGuess = new HashMap<>();
        Set<Long> predictors = new HashSet<>();
        for (Prediction p : all) {
            StandingsCalculator.Guess g = new StandingsCalculator.Guess(p.getUser().getId(),
                    p.getMatch().getId(), p.getHomeGoals(), p.getAwayGoals(), p.getCreatedAt());
            guesses.add(g);
            byMatchGuess.computeIfAbsent(g.matchId(), k -> new ArrayList<>()).add(g);
            predictors.add(p.getUser().getId());
        }
        List<Long> participants = RoundParticipants.select(toMembers(memberList), predictors);

        List<StandingsCalculator.FinishedMatch> fixed = new ArrayList<>();
        List<RoundChances.Pending> pending = new ArrayList<>();
        // зерно случайности — от состояния тура: пока счёт не менялся, проценты не прыгают
        long seed = week.toEpochDay();
        for (FootballMatch m : countingMatches) {
            ScoreDecisionService.Info info = infos.get(m.getId());
            if (info != null && info.kind().counted()) {
                int h = m.scoreHome(info.basis());
                int a = m.scoreAway(info.basis());
                fixed.add(new StandingsCalculator.FinishedMatch(m.getId(), h, a));
                seed = seed * 31 + m.getId() * 7 + h * 3 + a;
            } else if (info != null && info.kind().settled()) {
                continue; // отменён или не учитывается
            } else if (m.getStatus() == MatchStatus.CANCELLED
                    || m.getStatus() == MatchStatus.POSTPONED) {
                continue;
            } else {
                RoundChances.Pending p = RoundChances.pending(m,
                        byMatchGuess.getOrDefault(m.getId(), List.of()), now);
                pending.add(p);
                seed = seed * 31 + m.getId() * 5 + p.startHome() * 3 + p.startAway();
            }
        }
        if (fixed.isEmpty() && pending.isEmpty()) {
            return List.of();
        }
        return RoundChances.estimate(fixed, pending, guesses, participants, rules.tiebreakers(),
                rules.scoring(), jokers, outOfCompetition, friendly, seed);
    }

    /**
     * Кто в туре уже сдал прогноз — только имена.
     *
     * Владельцу это видно до собственного прогноза: ему собирать тур и напоминать
     * забывшим, а по именам чужой прогноз не узнать. Сами прогнозы остаются закрытыми по
     * общему правилу группы, в том числе для него.
     *
     * @param done true — у кого загадывать больше нечего; false — кто начал, но ход ещё есть
     */
    private List<String> whoSubmitted(List<GroupMember> memberList,
                                      List<FootballMatch> countingMatches,
                                      Map<Long, List<Prediction>> byMatch, Rules rules,
                                      Instant now, boolean done) {
        Set<Long> openNow = new HashSet<>();
        Map<Long, Set<Long>> byUser = new HashMap<>();
        for (FootballMatch m : countingMatches) {
            if (!RevealPolicy.locked(now, rules.lockAt(m.getKickoffAt()), m.getStatus())) {
                openNow.add(m.getId());
            }
            for (Prediction p : byMatch.getOrDefault(m.getId(), List.of())) {
                byUser.computeIfAbsent(p.getUser().getId(), k -> new HashSet<>()).add(m.getId());
            }
        }
        List<String> names = new ArrayList<>();
        for (GroupMember gm : memberList) {
            Set<Long> his = byUser.get(gm.getUser().getId());
            if (his == null || his.isEmpty()) {
                continue;
            }
            boolean hasMove = false;
            for (Long id : openNow) {
                if (!his.contains(id)) {
                    hasMove = true;
                    break;
                }
            }
            if (hasMove != done) {
                names.add(UserLabel.of(gm.getUser()).username());
            }
        }
        return names;
    }

    private List<StandingRow> provisional(List<FootballMatch> weekMatches, List<GroupMember> memberList,
                                          List<Prediction> all, Rules rules, Map<Long, UserLabel> names,
                                          Map<Long, ScoreDecisionService.Info> infos,
                                          Map<Long, Long> jokers, LeaderService.Jerseys jerseys,
                                          List<TiebreakNotes.Score> scoresOut,
                                          Set<Long> outOfCompetition) {
        List<StandingsCalculator.FinishedMatch> finished = new ArrayList<>();
        // идущие матчи считаем отдельно: по ним видно, что будет, «если так и закончится»
        List<StandingsCalculator.FinishedMatch> live = new ArrayList<>();
        for (FootballMatch m : weekMatches) {
            ScoreDecisionService.Info info = infos.get(m.getId());
            if (info.kind().counted()) {
                finished.add(new StandingsCalculator.FinishedMatch(m.getId(),
                        m.scoreHome(info.basis()), m.scoreAway(info.basis())));
            } else if (m.getStatus() == MatchStatus.LIVE && m.getLiveHome() != null
                    && m.getLiveAway() != null) {
                live.add(new StandingsCalculator.FinishedMatch(m.getId(),
                        m.getLiveHome(), m.getLiveAway()));
            }
        }
        if (finished.isEmpty() && live.isEmpty()) {
            return new ArrayList<>();
        }
        List<StandingsCalculator.Guess> guesses = new ArrayList<>();
        Set<Long> predictors = new HashSet<>();
        for (Prediction p : all) {
            guesses.add(new StandingsCalculator.Guess(p.getUser().getId(), p.getMatch().getId(),
                    p.getHomeGoals(), p.getAwayGoals(), p.getCreatedAt()));
            predictors.add(p.getUser().getId());
        }
        List<Long> participants = RoundParticipants.select(toMembers(memberList), predictors);
        // баллы за сыгранное
        Map<Long, Integer> settled = new HashMap<>();
        for (StandingsCalculator.Row r : StandingsCalculator.calculate(
                participants, finished, guesses, rules.tiebreakers(), rules.scoring(), jokers)) {
            settled.put(r.userId(), r.points());
        }
        // места считаем с учётом идущих матчей: таблица отвечает на вопрос «а если так и закончится»
        List<StandingsCalculator.FinishedMatch> withLive = new ArrayList<>(finished);
        withLive.addAll(live);
        List<StandingsCalculator.Row> rows = StandingsCalculator.calculate(
                participants, withLive, guesses, rules.tiebreakers(), rules.scoring(), jokers);

        // показатели тех, кто сравнялся по баллам: по ним и расставлены места
        for (StandingsCalculator.Row r : rows) {
            scoresOut.add(new TiebreakNotes.Score(r.userId(), r.points(), r.exactScores(),
                    r.goalDiffHits(), r.goalError(), r.submittedAt()));
        }
        Map<Long, String> tiebreaks = TiebreakNotes.rowNotes(scoresOut, rules.tiebreakers());

        List<StandingRow> result = new ArrayList<>();
        for (StandingsCalculator.Row r : rows) {
            // победитель и проигравший определяются только по окончании тура
            UserLabel who = names.getOrDefault(r.userId(), UserLabel.UNKNOWN);
            int done = settled.getOrDefault(r.userId(), 0);
            result.add(new StandingRow(r.userId(), who.username(), who.badge(), r.place(),
                    done, r.points() - done, r.exactScores(), r.outcomeHits(), r.goalDiffHits(),
                    r.goalError(), false, false, jerseys.leader(r.userId()),
                    jerseys.lastWinner(r.userId()),
                    tiebreaks.get(r.userId()),
                    outOfCompetition.contains(r.userId())));
        }
        return result;
    }

    // ------------------------------------------------------------------ сохранение прогнозов

    /**
     * Сохраняет прогнозы на все открытые матчи тура одной операцией. После сохранения их нельзя
     * изменить: это гарантирует и код, и триггер в базе данных. В этот момент правила тура
     * фиксируются, если до этого в группе никто не сохранял прогноз на этот тур.
     */
    @Transactional
    public SubmitResult submit(AppUser user, Long groupId, LocalDate week, SubmitRequest request) {
        access.require(user, groupId);
        return submitAs(user, user.getId(), groupId, week, request);
    }

    /**
     * Прогноз за подопечного участника: вносит тот, кого владелец на это отметил.
     *
     * Правила ровно те же, что и для своего прогноза: сроки, режим сдачи, запрет на
     * изменение после сохранения. Разница одна — рядом с прогнозом сохраняется, чьими
     * руками он сделан, и это видно всем в туре.
     */
    @Transactional
    public SubmitResult submitFor(AppUser actor, Long groupId, LocalDate week, Long memberId,
                                  SubmitRequest request) {
        requireProxy(actor, groupId, memberId);
        return submitAs(actor, memberId, groupId, week, request);
    }

    /**
     * Кому разрешено вносить прогнозы за участника. Отмечает владелец и только на себя,
     * поэтому проверка короткая: совпал ли вносящий с отметкой.
     */
    private GroupMember requireProxy(AppUser actor, Long groupId, Long memberId) {
        access.require(actor, groupId);
        GroupMember member = members.findMembership(groupId, memberId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "В этой группе нет такого участника"));
        if (!actor.getId().equals(member.getProxyBy())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Прогнозы за этого участника вносит только он сам");
        }
        return member;
    }

    /**
     * За кого я могу внести прогноз в этом туре и сколько матчей за них ещё не загадано.
     *
     * Список почти всегда пуст: подопечные учётки есть не у всех и не везде. Поэтому
     * считаем прямо здесь, без отдельного запроса с телефона.
     */
    private List<RoundDtos.ProxyMember> proxyMembers(List<GroupMember> memberList, Long me,
                                                     List<FootballMatch> countingMatches,
                                                     Set<Long> cancelledMatches,
                                                     Map<Long, List<Prediction>> byMatch,
                                                     Rules rules, Instant now) {
        List<RoundDtos.ProxyMember> out = new ArrayList<>();
        for (GroupMember gm : memberList) {
            if (!me.equals(gm.getProxyBy())) {
                continue;
            }
            Long his = gm.getUser().getId();
            int pending = 0;
            for (FootballMatch m : countingMatches) {
                if (cancelledMatches.contains(m.getId())
                        || m.getStatus() != MatchStatus.SCHEDULED
                        || RevealPolicy.locked(now, rules.lockAt(m.getKickoffAt()), m.getStatus())) {
                    continue;
                }
                boolean hasHis = false;
                for (Prediction p : byMatch.getOrDefault(m.getId(), List.of())) {
                    if (p.getUser().getId().equals(his)) {
                        hasHis = true;
                        break;
                    }
                }
                if (!hasHis) {
                    pending++;
                }
            }
            UserLabel label = UserLabel.of(gm.getUser());
            out.add(new RoundDtos.ProxyMember(his, label.username(), label.badge(), pending));
        }
        return out;
    }

    /**
     * Что осталось загадать за подопечного участника: матчи тура, открытые для него, и то,
     * что за него уже внесено. Отдельный экран, а не чужой тур целиком: чужие прогнозы в
     * нём не показываются, чтобы вносящий не подглядывал за остальных.
     */
    @Transactional(readOnly = true)
    public RoundDtos.ProxyRound proxyRound(AppUser actor, Long groupId, LocalDate week,
                                           Long memberId) {
        GroupMember member = requireProxy(actor, groupId, memberId);
        Membership ms = access.require(actor, groupId);
        requireRoundKey(week);
        List<FootballMatch> weekMatches = roundMatches.forRound(groupId, week);
        if (weekMatches.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "В этом туре нет матчей");
        }
        Set<Long> cancelled = roundMatches.cancelledIn(groupId, week);
        Rules rules = rulesService.rulesFor(ms.group(), week);
        TeamNameMap teamLabels = teamNames.mapFor(ms.group());
        Map<Long, Prediction> his = new HashMap<>();
        for (Prediction p : predictions.findForRound(groupId, week)) {
            if (p.getUser().getId().equals(memberId)) {
                his.put(p.getMatch().getId(), p);
            }
        }
        Instant now = Instant.now();
        List<RoundDtos.ProxyMatch> items = new ArrayList<>();
        int open = 0;
        for (FootballMatch m : weekMatches) {
            if (cancelled.contains(m.getId())) {
                continue;
            }
            Prediction p = his.get(m.getId());
            boolean locked = RevealPolicy.locked(now, rules.lockAt(m.getKickoffAt()), m.getStatus());
            boolean isOpen = m.getStatus() == MatchStatus.SCHEDULED && !locked && p == null;
            if (isOpen) {
                open++;
            }
            String note = p != null ? "прогноз уже внесён" : locked ? "приём закрыт" : null;
            items.add(new RoundDtos.ProxyMatch(m.getId(),
                    teamLabels.display(m.getHomeTeam()), teamLabels.display(m.getAwayTeam()),
                    m.getKickoffAt(), isOpen,
                    p == null ? null : p.getHomeGoals(), p == null ? null : p.getAwayGoals(),
                    note));
        }
        String title = groupRounds.findByGroupIdAndRoundKey(groupId, week)
                .map(com.example.predictor.domain.GroupRound::getTitle).orElse(null);
        String note = open == 0
                ? "Загадывать нечего: за этого участника всё внесено или приём уже закрыт"
                : rules.submissionMode().getDescription();
        return new RoundDtos.ProxyRound(memberId, UserLabel.of(member.getUser()).username(),
                member.getUser().getBadge(), week, title, items, open > 0, note);
    }

    private SubmitResult submitAs(AppUser actor, Long targetId, Long groupId, LocalDate week,
                                  SubmitRequest request) {
        Membership ms = access.require(actor, groupId);
        FriendGroup group = ms.group();
        requireRoundKey(week);
        if (week.isAfter(time.lastRoundKey())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Приём прогнозов на этот тур ещё не открыт: он слишком далеко впереди");
        }

        List<FootballMatch> weekMatches = roundMatches.forRound(groupId, week);
        if (weekMatches.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "В этом туре пока нет матчей: владелец группы ещё не выбрал их");
        }
        // загадывать за горизонтом может только тот, кто его видит; за участника
        // вносит владелец — проверяется тот, кто вносит
        horizon.require(actor, ms, weekMatches, Instant.now());

        // Фиксация правил и сохранение идут в одной транзакции: если проверка ниже не пройдёт,
        // откатится и фиксация.
        rulesService.freezeIfAbsent(group, week);
        Rules rules = rulesService.rulesFor(group, week);

        Long me = targetId;
        Set<Long> mineIds = new HashSet<>();
        for (Prediction p : predictions.findForRound(groupId, week)) {
            if (p.getUser().getId().equals(me)) {
                mineIds.add(p.getMatch().getId());
            }
        }

        Instant now = Instant.now();
        TeamNameMap teamLabels = teamNames.mapFor(group);
        // аннулированные матчи остаются в составе, но прогноза на них никто не ждёт
        Set<Long> cancelledMatches = roundMatches.cancelledIn(groupId, week);
        List<SubmissionValidator.MatchState> states = new ArrayList<>();
        Map<Long, FootballMatch> byId = new HashMap<>();
        for (FootballMatch m : weekMatches) {
            byId.put(m.getId(), m);
            states.add(new SubmissionValidator.MatchState(m.getId(),
                    teamLabels.display(m.getHomeTeam()) + " — " + teamLabels.display(m.getAwayTeam()),
                    m.getStatus(), rules.lockAt(m.getKickoffAt()), mineIds.contains(m.getId()),
                    m.getKickoffAt().atZone(time.zone()).toLocalDate(),
                    cancelledMatches.contains(m.getId())));
        }
        List<SubmissionValidator.Entry> entries = new ArrayList<>();
        for (Entry e : request.predictions()) {
            entries.add(new SubmissionValidator.Entry(e.matchId(), e.homeGoals(), e.awayGoals()));
        }

        try {
            SubmissionValidator.validate(now, Boolean.TRUE.equals(request.confirmed()), states, entries,
                    rules.submissionMode());
        } catch (SubmissionException ex) {
            throw new ResponseStatusException(HttpStatus.valueOf(ex.status()), ex.getMessage());
        }

        AppUser userRef = users.getReferenceById(me);
        // чужой рукой — отмечаем это в самом прогнозе; свой прогноз остаётся без отметки
        boolean byProxy = !actor.getId().equals(me);
        Long enteredBy = byProxy ? actor.getId() : null;
        List<Prediction> toSave = new ArrayList<>();
        for (SubmissionValidator.Entry e : entries) {
            toSave.add(new Prediction(group, userRef, byId.get(e.matchId()), e.homeGoals(),
                    e.awayGoals(), now, enteredBy));
        }
        try {
            predictions.saveAll(toSave);
            predictions.flush();
        } catch (DataIntegrityViolationException ex) {
            // например, двойное нажатие «Сохранить»
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Прогнозы уже сохранены. Обновите экран тура.");
        }
        return new SubmitResult(toSave.size(), now, byProxy
                ? "Прогноз внесён. Рядом с ним видно, что его сделали вы."
                : "Прогнозы сохранены. Теперь вы видите прогнозы других участников на эти матчи.");
    }

    // ------------------------------------------------------------------ вспомогательное

    /**
     * Одной строкой: как поставили остальные. Появляется, когда чужие прогнозы уже открыты,
     * — иначе это была бы подсказка.
     */
    private static String summaryOf(List<Prediction> forMatch, Prediction mine, boolean visible) {
        if (!visible || forMatch.size() < 2) {
            return null;
        }
        Map<String, Integer> byScore = new LinkedHashMap<>();
        for (Prediction p : forMatch) {
            byScore.merge(p.getHomeGoals() + ":" + p.getAwayGoals(), 1, Integer::sum);
        }
        String popular = null;
        int popularCount = 0;
        for (Map.Entry<String, Integer> e : byScore.entrySet()) {
            if (e.getValue() > popularCount) {
                popular = e.getKey();
                popularCount = e.getValue();
            }
        }
        StringBuilder text = new StringBuilder();
        if (popularCount > 1) {
            text.append(popularCount).append(" из ").append(forMatch.size())
                    .append(" поставили ").append(popular);
        } else {
            text.append("Все поставили по-разному");
        }
        if (mine != null) {
            String my = mine.getHomeGoals() + ":" + mine.getAwayGoals();
            if (byScore.getOrDefault(my, 0) == 1) {
                text.append(forMatch.size() > 1 ? ", вы единственный с " + my : "");
            }
        }
        return text.toString();
    }

    private static Integer pointsFor(FootballMatch m, Prediction p, ScoreDecisionService.Info info,
                                     Scoring scoring, boolean joker) {
        if (!info.kind().counted()) {
            return null;
        }
        int points = scoring.points(p.getHomeGoals(), p.getAwayGoals(),
                m.scoreHome(info.basis()), m.scoreAway(info.basis()));
        return joker ? points * 2 : points;
    }

    static List<RoundParticipants.Member> toMembers(List<GroupMember> list) {
        List<RoundParticipants.Member> result = new ArrayList<>();
        for (GroupMember gm : list) {
            result.add(new RoundParticipants.Member(gm.getUser().getId(), gm.getJoinedAt()));
        }
        return result;
    }

    /**
     * Форма команд перед матчем: ключ — турнир и название команды.
     *
     * Турнир в ключе не для порядка: в туре бывают матчи и Лиги чемпионов, и чемпионата, а
     * форма у команды в них разная. Показать рядом с матчем Лиги чемпионов форму из
     * чемпионата значило бы соврать — и наоборот.
     */
    private Map<String, String> formsOf(List<FootballMatch> weekMatches) {
        Map<String, String> forms = new HashMap<>();
        Map<Long, Set<String>> teamsOf = new LinkedHashMap<>();
        for (FootballMatch m : weekMatches) {
            if (m.getCompetition() == null) {
                continue;
            }
            Set<String> teams = teamsOf.computeIfAbsent(m.getCompetition().getId(),
                    k -> new java.util.LinkedHashSet<>());
            teams.add(m.getHomeTeam());
            teams.add(m.getAwayTeam());
        }
        if (teamsOf.isEmpty()) {
            return forms;
        }
        // что прислал источник вместе с таблицей турнира
        for (com.example.predictor.domain.StandingRowEntity row
                : standingRows.findByCompetitionIdIn(new ArrayList<>(teamsOf.keySet()))) {
            String form = com.example.predictor.feed.StandingsService.form(row.getForm());
            if (form != null) {
                forms.put(formKey(row.getCompetitionId(), row.getTeamName()), form);
            }
        }
        // чего не прислал, считаем сами — по матчам того же турнира
        for (Map.Entry<Long, Set<String>> e : teamsOf.entrySet()) {
            Set<String> missing = new java.util.LinkedHashSet<>();
            for (String team : e.getValue()) {
                if (!forms.containsKey(formKey(e.getKey(), team))) {
                    missing.add(team);
                }
            }
            for (Map.Entry<String, String> own : teamForm.formOf(missing, e.getKey()).entrySet()) {
                forms.put(formKey(e.getKey(), own.getKey()), own.getValue());
            }
        }
        return forms;
    }

    private static Long competitionId(FootballMatch m) {
        return m.getCompetition() == null ? null : m.getCompetition().getId();
    }

    private static String formKey(Long competitionId, String team) {
        return competitionId + "\u0000" + team;
    }

    private static RoundDtos.HeadToHeadView headToHeadOf(
            com.example.predictor.domain.MatchHeadToHead row) {
        if (row == null || row.getTotal() <= 0) {
            return null;
        }
        return new RoundDtos.HeadToHeadView(row.getTotal(), row.getHomeWins(), row.getDraws(),
                row.getAwayWins());
    }

    /**
     * Ключ тура — дата. Обычно это понедельник недели, но если в неделе несколько туров,
     * второй и следующие обозначаются ближайшими днями той же недели.
     */
    private static void requireRoundKey(LocalDate week) {
        if (week == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Тур не указан");
        }
    }
}
