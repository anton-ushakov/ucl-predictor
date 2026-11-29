package com.example.predictor.round;

import com.example.predictor.common.AppTime;
import com.example.predictor.domain.Competition;
import com.example.predictor.domain.FootballMatch;
import com.example.predictor.domain.FriendGroup;
import com.example.predictor.domain.GroupMember;
import com.example.predictor.domain.GroupRole;
import com.example.predictor.domain.GroupRound;
import com.example.predictor.domain.MatchStatus;
import com.example.predictor.domain.RoundMatch;
import com.example.predictor.domain.StandingRowEntity;
import com.example.predictor.group.RulesService;
import com.example.predictor.repository.CompetitionRepository;
import com.example.predictor.repository.FriendGroupRepository;
import com.example.predictor.repository.GroupMemberRepository;
import com.example.predictor.repository.MatchRepository;
import com.example.predictor.repository.RoundMatchRepository;
import com.example.predictor.repository.StandingRowRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * «Топ-матчи»: подборка самых интересных матчей пяти больших чемпионатов.
 *
 * Правило простое и честное: берём матч, если сумма мест его команд в своей таблице не
 * больше десяти. Второй против восьмого — десять, идёт; третий против шестого — девять,
 * идёт; десятый против двенадцатого — нет. Так в тур попадают дерби лидеров и не попадают
 * игры из середины таблицы, и список не зависит от чьего-то вкуса.
 *
 * Ориентир — номер тура чемпионата, а не календарь: тур Англии бывает растянут с пятницы на
 * вторник, и делить его по неделям бессмысленно. Матчи разных стран с одним и тем же номером
 * тура попадают в один тур группы: на пять чемпионатов это обычно три-шесть матчей — как раз
 * на один вечер прогнозов.
 */
@Service
public class TopMatchesService {

    private static final Logger log = LoggerFactory.getLogger(TopMatchesService.class);

    /** Коды чемпионатов, из которых собираем подборку. */
    static final List<String> LEAGUES = List.of("PL", "PD", "SA", "FL1", "BL1");

    /** Сумма мест команд, при которой матч считается топовым. */
    static final int MAX_PLACES_SUM = 10;

    /** Название тура с подборкой. */
    static final String TITLE = "Топ-матчи";

    /**
     * На сколько дней могут разойтись начала туров разных чемпионатов, чтобы считать их
     * одним туром подборки. Два дня — это пятница-воскресенье: выходные собираются вместе,
     * а туры середины недели остаются отдельными.
     */
    static final int MERGE_DAYS = 2;

    private final FriendGroupRepository groups;
    private final GroupMemberRepository members;
    private final CompetitionRepository competitions;
    private final MatchRepository matches;
    private final StandingRowRepository standings;
    private final RoundMatchRepository selection;
    private final AutoRounds autoRounds;
    private final RulesService rulesService;
    private final AppTime time;

    public TopMatchesService(FriendGroupRepository groups, GroupMemberRepository members,
                             CompetitionRepository competitions, MatchRepository matches,
                             StandingRowRepository standings, RoundMatchRepository selection,
                             AutoRounds autoRounds, RulesService rulesService, AppTime time) {
        this.groups = groups;
        this.members = members;
        this.competitions = competitions;
        this.matches = matches;
        this.standings = standings;
        this.selection = selection;
        this.autoRounds = autoRounds;
        this.rulesService = rulesService;
        this.time = time;
    }

    /** Матч подборки: нужен и для показа, и для отбора. */
    public record Pick(FootballMatch match, int placesSum, Integer matchday) {
    }

    /** Проходит по группам, у которых подборка включена. Возвращает число добавленных матчей. */
    @Transactional
    public int run() {
        List<FriendGroup> wanting = new ArrayList<>();
        for (FriendGroup group : groups.findAll()) {
            if (group.isTopMatches()) {
                wanting.add(group);
            }
        }
        if (wanting.isEmpty()) {
            return 0;
        }
        List<Bundle> bundles = bundles();
        if (bundles.isEmpty()) {
            // Почему пусто — видно только здесь, поэтому говорим вслух: без этого
            // выключенная таблица чемпионата выглядит как сломанная подборка.
            log.info("Топ-матчи: подходящих матчей нет. {}", why());
            return 0;
        }
        for (Bundle bundle : bundles) {
            log.info("Топ-матчи: тур {} — матчей {}, с {}", bundle.sourceKey(),
                    bundle.picks().size(), bundle.anchor());
        }
        int added = 0;
        for (FriendGroup group : wanting) {
            try {
                added += apply(group, bundles);
            } catch (RuntimeException e) {
                log.warn("Топ-матчи группы {} не собрались: {}", group.getId(), e.getMessage());
            }
        }
        if (added > 0) {
            log.info("Топ-матчи: матчей добавлено в туры {}", added);
        }
        return added;
    }

    /** Почему подборка пуста: чаще всего нет таблицы чемпионата или правило никого не прошло. */
    private String why() {
        List<String> noTable = new ArrayList<>();
        int candidates = 0;
        for (Competition competition : competitions.findByEnabledTrueOrderBySortOrderAscNameAsc()) {
            if (competition.getCode() == null || !LEAGUES.contains(competition.getCode())) {
                continue;
            }
            if (placesOf(competition.getId()).isEmpty()) {
                noTable.add(competition.getCode());
            } else {
                candidates++;
            }
        }
        if (!noTable.isEmpty()) {
            return "нет таблиц турниров: " + String.join(", ", noTable)
                    + " — без них сумму мест не посчитать";
        }
        if (candidates == 0) {
            return "ни один из пяти чемпионатов не включён в турнирах";
        }
        return "таблицы есть, но ни в одной паре сумма мест не укладывается в "
                + MAX_PLACES_SUM;
    }

    /** Собирает подборку для одной группы. */
    @Transactional
    public int apply(FriendGroup group) {
        return apply(group, bundles());
    }

    private int apply(FriendGroup group, List<Bundle> bundles) {
        Long ownerId = ownerOf(group.getId());
        if (ownerId == null) {
            return 0;
        }
        Instant now = Instant.now();
        int added = 0;
        for (Bundle bundle : bundles) {
            GroupRound round = autoRounds.findOrCreate(group.getId(), bundle.sourceKey(), TITLE,
                    bundle.anchor(), ownerId, now);
            for (Pick pick : bundle.picks()) {
                FootballMatch m = pick.match();
                if (selection.findByGroupIdAndMatchId(group.getId(), m.getId()).isPresent()) {
                    continue;
                }
                Instant lockAt = rulesService.rulesFor(group, round.getRoundKey())
                        .lockAt(m.getKickoffAt());
                if (RevealPolicy.locked(now, lockAt, m.getStatus())) {
                    continue;
                }
                selection.save(new RoundMatch(group.getId(), round.getRoundKey(), m.getId(),
                        ownerId, now));
                added++;
            }
        }
        return added;
    }

    /** Тур подборки: матчи нескольких чемпионатов, которые играются в одни и те же дни. */
    public record Bundle(String sourceKey, LocalDate anchor, List<Pick> picks) {
    }

    /** Тур одного чемпионата: его номер и матчи подборки из него. */
    private record LeagueRound(String code, String matchday, List<Pick> picks, Instant start) {
    }

    /**
     * Раскладывает отобранные матчи по турам подборки.
     *
     * Ориентир — номер тура чемпионата, а не календарь: в одну неделю у одной страны бывает
     * два тура, у другой ни одного, и «неделя» тут ничего не значит. Туры разных стран
     * попадают в один тур подборки, если начинаются в близкие дни: так выходные собираются
     * вместе, а середина недели остаётся отдельным туром. Второй тур того же чемпионата в
     * один тур подборки не попадёт никогда — это и есть граница между серединой недели и
     * выходными.
     */
    public List<Bundle> bundles() {
        return bundleUp(picks(), time.zone());
    }

    /** Та же раскладка отдельно от базы: по ней и проверяется правило. */
    static List<Bundle> bundleUp(List<Pick> all, ZoneId zone) {
        // матчи одного тура одного чемпионата — вместе
        Map<String, List<Pick>> byLeagueRound = new LinkedHashMap<>();
        for (Pick pick : all) {
            String code = codeOf(pick.match());
            String matchday = pick.matchday() == null
                    ? "d" + LocalDate.ofInstant(pick.match().getKickoffAt(), zone)
                    : String.valueOf(pick.matchday());
            byLeagueRound.computeIfAbsent(code + ":" + matchday, k -> new ArrayList<>()).add(pick);
        }

        List<LeagueRound> leagueRounds = new ArrayList<>();
        for (Map.Entry<String, List<Pick>> e : byLeagueRound.entrySet()) {
            String[] parts = e.getKey().split(":", 2);
            List<Pick> picks = new ArrayList<>(e.getValue());
            picks.sort(Comparator.comparing(p -> p.match().getKickoffAt()));
            leagueRounds.add(new LeagueRound(parts[0], parts[1], picks,
                    picks.get(0).match().getKickoffAt()));
        }
        leagueRounds.sort(Comparator.comparing(LeagueRound::start));

        List<List<LeagueRound>> groups = new ArrayList<>();
        for (LeagueRound round : leagueRounds) {
            List<LeagueRound> fits = null;
            for (List<LeagueRound> candidate : groups) {
                if (sameLeague(candidate, round.code())) {
                    continue;
                }
                Instant start = candidate.get(0).start();
                if (round.start().isBefore(start.plus(Duration.ofDays(MERGE_DAYS)))) {
                    fits = candidate;
                    break;
                }
            }
            if (fits == null) {
                fits = new ArrayList<>();
                groups.add(fits);
            }
            fits.add(round);
        }

        List<Bundle> bundles = new ArrayList<>();
        for (List<LeagueRound> group : groups) {
            List<Pick> picks = new ArrayList<>();
            for (LeagueRound round : group) {
                picks.addAll(round.picks());
            }
            picks.sort(Comparator.comparing(p -> p.match().getKickoffAt()));
            LeagueRound first = group.get(0);
            bundles.add(new Bundle("TOP:" + first.code() + "-" + first.matchday(),
                    LocalDate.ofInstant(first.start(), zone), picks));
        }
        return bundles;
    }

    private static boolean sameLeague(List<LeagueRound> group, String code) {
        for (LeagueRound round : group) {
            if (round.code().equals(code)) {
                return true;
            }
        }
        return false;
    }

    private static String codeOf(FootballMatch m) {
        return m.getCompetition() == null || m.getCompetition().getCode() == null
                ? "X" : m.getCompetition().getCode();
    }

    /**
     * Матчи, прошедшие правило суммы мест, из всех пяти чемпионатов. Считается один раз на
     * прогон и годится для всех групп: правило от группы не зависит.
     */
    @Transactional(readOnly = true)
    public List<Pick> picks() {
        LocalDate from = time.currentWeek();
        LocalDate to = time.lastPredictableWeek().plusDays(6);
        List<Pick> picks = new ArrayList<>();
        for (Competition competition : competitions.findByEnabledTrueOrderBySortOrderAscNameAsc()) {
            if (competition.getCode() == null || !LEAGUES.contains(competition.getCode())) {
                continue;
            }
            Map<Long, Integer> places = placesOf(competition.getId());
            if (places.isEmpty()) {
                // таблицы ещё нет — без неё правило не посчитать
                continue;
            }
            for (FootballMatch m : matches.findForSelection(competition.getId(), null, from, to)) {
                if (m.getStatus() != MatchStatus.SCHEDULED) {
                    continue;
                }
                Integer home = places.get(m.getHomeTeamId());
                Integer away = places.get(m.getAwayTeamId());
                if (home == null || away == null) {
                    continue;
                }
                int sum = home + away;
                if (sum <= MAX_PLACES_SUM) {
                    picks.add(new Pick(m, sum, m.getMatchday()));
                }
            }
        }
        // сначала самые заметные пары: второй с третьим впереди второго с восьмым
        picks.sort(Comparator.comparingInt(Pick::placesSum)
                .thenComparing(p -> p.match().getKickoffAt()));
        return picks;
    }

    /** Место каждой команды в таблице своего чемпионата: номер команды у источника → место. */
    private Map<Long, Integer> placesOf(Long competitionId) {
        Map<Long, Integer> places = new HashMap<>();
        for (StandingRowEntity row
                : standings.findByCompetitionIdOrderByGroupLabelAscPositionAsc(competitionId)) {
            if (row.getTeamExternalId() != null) {
                places.put(row.getTeamExternalId(), row.getPosition());
            }
        }
        return places;
    }

    private Long ownerOf(Long groupId) {
        for (GroupMember gm : members.findAllWithUser(groupId)) {
            if (gm.getRole() == GroupRole.OWNER) {
                return gm.getUser().getId();
            }
        }
        return null;
    }
}
