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
 * Правило относительное, а не пороговое: в каждом чемпионате считаем сумму мест обеих
 * команд для каждой пары тура и берём три пары с наименьшей суммой. Второй с третьим
 * впереди второго с восьмым, и список не зависит от чьего-то вкуса.
 *
 * Раньше брался порог — сумма не больше десяти. Он подводил ровно тогда, когда нужен:
 * в тур, где лидеры играют со слабыми соперниками, не проходил никто, и подборки не
 * было вовсе. Три лучшие пары есть всегда, какой бы ни выдался тур.
 *
 * Если в туре подборки набралось меньше, чем просит группа (по умолчанию восемь, но
 * число настраивается), — такое бывает, когда играют один-два чемпионата, — берём ещё по
 * одному матчу из каждого, и так пока не наберётся. Когда матчей в туре меньше в принципе,
 * тур собирается из того, что есть, и группе об этом говорится: поднимать минимум
 * бесполезно, больше в этом туре чемпионаты не играют.
 *
 * Ориентир — номер тура чемпионата, а не календарь: тур Англии бывает растянут с пятницы на
 * вторник, и делить его по неделям бессмысленно. Матчи разных стран с одним и тем же номером
 * тура попадают в один тур группы.
 */
@Service
public class TopMatchesService {

    private static final Logger log = LoggerFactory.getLogger(TopMatchesService.class);

    /** Коды чемпионатов, из которых собираем подборку. */
    static final List<String> LEAGUES = List.of("PL", "PD", "SA", "FL1", "BL1");

    /**
     * Сколько матчей берём из каждого чемпионата: три пары с наименьшей суммой мест.
     * Порог на саму сумму не годился — в неделю, когда лидеры играют со слабыми, он
     * не пропускал никого, и тура не было вовсе.
     */
    static final int TOP_PER_LEAGUE = 3;

    /**
     * Сколько матчей должно быть в туре по умолчанию: на трёх-четырёх прогноз не
     * чувствуется туром. Каждая группа может поставить своё число в настройках.
     */
    static final int MIN_MATCHES = 8;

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
    private final RoundMatches roundMatches;
    private final RulesService rulesService;
    private final AppTime time;
    private final com.example.predictor.notify.TopMatchesAlerts alerts;
    private final com.example.predictor.repository.PredictionRepository predictions;

    public TopMatchesService(FriendGroupRepository groups, GroupMemberRepository members,
                             CompetitionRepository competitions, MatchRepository matches,
                             StandingRowRepository standings, RoundMatchRepository selection,
                             AutoRounds autoRounds, RoundMatches roundMatches,
                             RulesService rulesService, AppTime time,
                             com.example.predictor.notify.TopMatchesAlerts alerts,
                             com.example.predictor.repository.PredictionRepository predictions) {
        this.alerts = alerts;
        this.predictions = predictions;
        this.roundMatches = roundMatches;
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

    /**
     * Матч подборки: нужен и для показа, и для отбора.
     *
     * bestPlace — место той из двух команд, которая в таблице выше. Сумма мест одна и та же
     * у 5–10 и у 7–8, но в первой паре играет команда посильнее, и смотреть такой матч
     * интереснее, поэтому при равной сумме он идёт первым.
     */
    public record Pick(FootballMatch match, int placesSum, int bestPlace, Integer matchday) {
    }

    /**
     * Чем матч важнее: сначала сумма мест, при равной сумме — у кого выше лучшая команда,
     * и уже потом время начала, чтобы порядок не зависел от того, как матчи пришли из базы.
     */
    static final Comparator<Pick> BY_IMPORTANCE = Comparator.comparingInt(Pick::placesSum)
            .thenComparingInt(Pick::bestPlace)
            .thenComparing(p -> p.match().getKickoffAt());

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
            log.info("Топ-матчи: тур {} — матчей доступно {}, с {}", bundle.sourceKey(),
                    bundle.available(), bundle.anchor());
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
        return "таблицы есть, но ближайших матчей этих чемпионатов пока не загружено";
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
        int minMatches = group.getTopMatchesMin();
        int added = 0;
        for (Bundle bundle : bundles) {
            GroupRound round = autoRounds.findOrCreateNear(group.getId(), bundle.sourceKey(),
                    "TOP:", TITLE, bundle.anchor(), MERGE_DAYS, ownerId, now);
            // Матчей в природе меньше, чем просили: сказать об этом нужно, иначе тур из
            // пяти матчей выглядит поломкой подборки, а поднимать минимум бесполезно —
            // больше в этом туре просто не играют.
            if (bundle.available() < minMatches) {
                alerts.tooFew(group, round.getRoundKey(), bundle.available(), minMatches, now);
            }
            // Тур уже идёт — состав закрыт. Источник иногда отдаёт матч, которого раньше
            // не было, и раньше он молча дописывался в тур с уже сыгранными матчами: у
            // одних прогноз на него есть, у других его не было и быть не могло. Теперь
            // матч остаётся в стороне, а владелец решает сам.
            boolean closed = autoRounds.started(group.getId(), round.getRoundKey(), now);
            List<Pick> wanted = bundle.picks(minMatches);
            List<RoundMatch> rows = selection.findByGroupIdAndRoundWeek(group.getId(),
                    round.getRoundKey());
            if (!closed && rebuildable(group.getId(), round.getRoundKey(), now)) {
                added += rebuild(group, round, wanted, rows, ownerId, now);
                continue;
            }
            // Сколько матчей каждого чемпионата в туре уже есть и сколько их там должно
            // быть. Подборка пересобирается каждые полчаса, и таблицы за это время
            // меняются: вчера лучшей парой Испании была одна, сегодня другая. Прежние
            // матчи из тура открытого тура не убираются — на них уже загадывают, — поэтому
            // без счёта по чемпионатам тур только разрастается: было 15, стало 17.
            Map<Long, Integer> have = new HashMap<>();
            for (FootballMatch m : roundMatches.forRound(group.getId(), round.getRoundKey())) {
                if (m.getCompetition() != null) {
                    have.merge(m.getCompetition().getId(), 1, Integer::sum);
                }
            }
            Map<Long, Integer> want = new HashMap<>();
            for (Pick pick : wanted) {
                Competition c = pick.match().getCompetition();
                if (c != null) {
                    want.merge(c.getId(), 1, Integer::sum);
                }
            }
            for (Pick pick : wanted) {
                FootballMatch m = pick.match();
                if (selection.findByGroupIdAndMatchId(group.getId(), m.getId()).isPresent()) {
                    continue;
                }
                Long competitionId = m.getCompetition() == null ? null : m.getCompetition().getId();
                if (competitionId != null
                        && have.getOrDefault(competitionId, 0) >= want.getOrDefault(competitionId, 0)) {
                    // от этого чемпионата в туре уже столько матчей, сколько нужно
                    continue;
                }
                if (lockedNow(group, round, m, now)) {
                    continue;
                }
                if (closed) {
                    alerts.notAdded(group, round.getRoundKey(), m.getId(),
                            m.getHomeTeam() + " — " + m.getAwayTeam(), now);
                    continue;
                }
                selection.save(RoundMatch.auto(group.getId(), round.getRoundKey(), m.getId(),
                        ownerId, now));
                if (competitionId != null) {
                    have.merge(competitionId, 1, Integer::sum);
                }
                added++;
            }
        }
        return added;
    }

    /**
     * Можно ли ещё пересобрать состав тура по свежей таблице.
     *
     * Можно, пока тур не открылся участникам (до первого матча больше недели) и пока на
     * него никто не загадал: владелец и администратор видят тур раньше всех и могут
     * сделать прогноз заранее — с этой минуты состав замораживается, как у открытого.
     */
    private boolean rebuildable(Long groupId, LocalDate roundKey, Instant now) {
        List<FootballMatch> current = roundMatches.forRound(groupId, roundKey);
        if (!current.isEmpty() && RoundHorizon.openToMembers(current, now)) {
            return false;
        }
        return predictions.findForRound(groupId, roundKey).isEmpty();
    }

    /**
     * Приводит тур к нынешней подборке: матчи подборки, которые из неё выпали, убирает,
     * недостающие добавляет. Матчи, добавленные руками, и аннулированные владельцем
     * остаются как есть. Так тур, собранный за месяц по старой таблице, к открытию
     * выглядит так, будто его собрали сегодня, и лишних «добавленных до восьми» матчей,
     * набежавших, пока не все чемпионаты были загружены, в нём не остаётся.
     */
    private int rebuild(FriendGroup group, GroupRound round, List<Pick> wanted,
                        List<RoundMatch> rows, Long ownerId, Instant now) {
        java.util.Set<Long> wantedIds = new java.util.HashSet<>();
        for (Pick pick : wanted) {
            wantedIds.add(pick.match().getId());
        }
        int removed = 0;
        java.util.Set<Long> present = new java.util.HashSet<>();
        for (RoundMatch row : rows) {
            if (row.isAutoSelected() && !row.isCancelled() && !wantedIds.contains(row.getMatchId())) {
                selection.delete(row);
                removed++;
            } else {
                present.add(row.getMatchId());
            }
        }
        int added = 0;
        for (Pick pick : wanted) {
            FootballMatch m = pick.match();
            if (present.contains(m.getId())
                    || selection.findByGroupIdAndMatchId(group.getId(), m.getId()).isPresent()) {
                continue;
            }
            if (lockedNow(group, round, m, now)) {
                continue;
            }
            selection.save(RoundMatch.auto(group.getId(), round.getRoundKey(), m.getId(),
                    ownerId, now));
            added++;
        }
        if (removed > 0 || added > 0) {
            log.info("Топ-матчи группы {}: тур {} пересобран по свежей таблице — убрано {}, добавлено {}",
                    group.getId(), round.getRoundKey(), removed, added);
        }
        return added;
    }

    private boolean lockedNow(FriendGroup group, GroupRound round, FootballMatch m, Instant now) {
        Instant lockAt = rulesService.rulesFor(group, round.getRoundKey()).lockAt(m.getKickoffAt());
        return RevealPolicy.locked(now, lockAt, m.getStatus());
    }

    /**
     * Тур подборки: туры нескольких чемпионатов, которые играются в одни и те же дни.
     *
     * Матчи хранятся по чемпионатам, а не общим списком, потому что отбор зависит от
     * группы: минимум матчей у каждой свой, и один и тот же тур для одной группы выйдет
     * из восьми матчей, а для другой — из десяти.
     */
    public record Bundle(String sourceKey, LocalDate anchor, List<LeagueRound> leagues) {

        /** Матчи тура при таком минимуме. */
        public List<Pick> picks(int minMatches) {
            return select(leagues, minMatches);
        }

        /** Сколько матчей вообще есть: больше этого не набрать, какой минимум ни ставь. */
        public int available() {
            int total = 0;
            for (LeagueRound round : leagues) {
                total += round.picks().size();
            }
            return total;
        }
    }

    /** Тур одного чемпионата: его номер и матчи подборки из него. */
    record LeagueRound(String code, String matchday, List<Pick> picks, Instant start) {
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
        Candidates candidates = candidates();
        return bundleUp(candidates.picks(), candidates.starts(), time.zone());
    }

    /** Та же раскладка отдельно от базы: по ней и проверяется правило. */
    static List<Bundle> bundleUp(List<Pick> all, ZoneId zone) {
        return bundleUp(all, Map.of(), zone);
    }

    /**
     * starts — когда на самом деле начался каждый тур чемпионата, включая уже сыгранные
     * матчи. Без этого тур, у которого остались только поздние матчи, выглядит начавшимся
     * позже и склеивается с чужим туром середины недели. Туры без единого подходящего
     * матча тоже участвуют: по ним тур подборки сохраняет своё имя и не задваивается.
     */
    static List<Bundle> bundleUp(List<Pick> all, Map<String, Instant> starts, ZoneId zone) {
        // матчи одного тура одного чемпионата — вместе
        Map<String, List<Pick>> byLeagueRound = new LinkedHashMap<>();
        for (Pick pick : all) {
            String key = roundKeyOf(codeOf(pick.match()), pick.matchday(),
                    pick.match().getKickoffAt(), zone);
            byLeagueRound.computeIfAbsent(key, k -> new ArrayList<>()).add(pick);
        }

        Map<String, Instant> allStarts = new LinkedHashMap<>(starts);
        for (Map.Entry<String, List<Pick>> e : byLeagueRound.entrySet()) {
            for (Pick pick : e.getValue()) {
                allStarts.merge(e.getKey(), pick.match().getKickoffAt(),
                        (a, b) -> a.isBefore(b) ? a : b);
            }
        }

        List<LeagueRound> leagueRounds = new ArrayList<>();
        for (Map.Entry<String, Instant> e : allStarts.entrySet()) {
            String[] parts = e.getKey().split(":", 2);
            List<Pick> picks = new ArrayList<>(
                    byLeagueRound.getOrDefault(e.getKey(), List.of()));
            picks.sort(Comparator.comparing(p -> p.match().getKickoffAt()));
            leagueRounds.add(new LeagueRound(parts[0], parts[1], picks, e.getValue()));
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
            // Имя тура подборки — по самому раннему туру чемпионата в нём, даже если
            // все его матчи уже сыграны: по этому имени тур и узнаётся при следующем
            // прогоне, и понедельничные матчи попадают в субботний тур, а не в новый.
            LeagueRound first = group.get(0);
            List<LeagueRound> withPicks = new ArrayList<>();
            for (LeagueRound round : group) {
                if (!round.picks().isEmpty()) {
                    withPicks.add(round);
                }
            }
            if (withPicks.isEmpty()) {
                continue;
            }
            bundles.add(new Bundle("TOP:" + first.code() + "-" + first.matchday(),
                    LocalDate.ofInstant(first.start(), zone), List.copyOf(withPicks)));
        }
        return bundles;
    }

    /**
     * Какие матчи попадут в тур подборки.
     *
     * Из каждого чемпионата — три пары с наименьшей суммой мест: это его главные матчи
     * тура, и считается она внутри своего чемпионата, где второй с третьим и есть вершина.
     * Сумма у двух пар совпала (5–10 и 7–8) — впереди та, где играет команда выше.
     * Дальше смотрим, сколько матчей вышло всего: меньше восьми — берём ещё по одному
     * матчу из каждого чемпионата, у которого тур есть, и так проход за проходом, пока
     * не станет восемь или больше. Так тур недели, где играет один-два чемпионата, не
     * превращается в три матча, а чемпионаты остаются равны между собой.
     */
    static List<Pick> select(List<LeagueRound> group, int minMatches) {
        Map<String, List<Pick>> byLeague = new LinkedHashMap<>();
        for (LeagueRound round : group) {
            List<Pick> sorted = new ArrayList<>(round.picks());
            sorted.sort(BY_IMPORTANCE);
            byLeague.merge(round.code(), sorted, (a, b) -> {
                a.addAll(b);
                a.sort(BY_IMPORTANCE);
                return a;
            });
        }

        List<Pick> chosen = new ArrayList<>();
        Map<String, Integer> taken = new HashMap<>();
        for (Map.Entry<String, List<Pick>> e : byLeague.entrySet()) {
            int count = Math.min(TOP_PER_LEAGUE, e.getValue().size());
            chosen.addAll(e.getValue().subList(0, count));
            taken.put(e.getKey(), count);
        }

        // Добираем целыми проходами: по одному матчу из каждого чемпионата, у которого
        // тур есть. Проход не прерывается на восьмом матче — иначе у одной страны было бы
        // четыре матча, у другой три, без всякой причины, кроме порядка перебора. Восемь —
        // нижняя граница, перескочить её на матч-другой не страшно.
        while (chosen.size() < minMatches) {
            boolean grew = false;
            for (Map.Entry<String, List<Pick>> e : byLeague.entrySet()) {
                int next = taken.get(e.getKey());
                if (next >= e.getValue().size()) {
                    continue;
                }
                chosen.add(e.getValue().get(next));
                taken.merge(e.getKey(), 1, Integer::sum);
                grew = true;
            }
            if (!grew) {
                // матчи кончились: восьми не набралось, но что есть — то есть
                break;
            }
        }

        chosen.sort(Comparator.comparing(p -> p.match().getKickoffAt()));
        return chosen;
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
     * Все ближайшие матчи пяти чемпионатов с посчитанной суммой мест. Отбор идёт позже,
     * внутри тура: три лучшие пары чемпионата зависят от того, какие матчи с ним в одном
     * туре, а не от общего списка. Считается один раз на прогон и годится для всех групп.
     */
    @Transactional(readOnly = true)
    public List<Pick> picks() {
        return candidates().picks();
    }

    /**
     * Матчи для отбора и настоящее начало каждого тура чемпионата.
     *
     * Начало считается по всем матчам тура, включая уже сыгранные. Иначе выходит так:
     * суббота и воскресенье отыграны, в туре Италии остались два понедельничных матча —
     * и по ним «тур Италии» начинается в понедельник, рядом с английским туром середины
     * недели. На деле он начался в субботу и идёт вместе с прошлым туром Англии.
     */
    @Transactional(readOnly = true)
    public Candidates candidates() {
        LocalDate from = time.currentWeek();
        LocalDate to = time.lastPredictableWeek().plusDays(6);
        // двух недель назад хватает: тур чемпионата не растягивается дольше
        LocalDate earlier = from.minusWeeks(2);
        Map<String, Instant> starts = new LinkedHashMap<>();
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
            for (FootballMatch m
                    : matches.findForSelection(competition.getId(), null, earlier, to)) {
                if (m.getKickoffAt() == null) {
                    continue;
                }
                String key = roundKeyOf(competition.getCode(), m.getMatchday(), m.getKickoffAt(),
                        time.zone());
                starts.merge(key, m.getKickoffAt(), (a, b) -> a.isBefore(b) ? a : b);
                if (m.getStatus() != MatchStatus.SCHEDULED) {
                    continue;
                }
                Integer home = places.get(m.getHomeTeamId());
                Integer away = places.get(m.getAwayTeamId());
                if (home == null || away == null) {
                    continue;
                }
                picks.add(new Pick(m, home + away, Math.min(home, away), m.getMatchday()));
            }
        }
        // сначала самые заметные пары: второй с третьим впереди второго с восьмым
        picks.sort(BY_IMPORTANCE);
        return new Candidates(picks, starts);
    }

    /**
     * Матчи для отбора и начало каждого тура чемпионата: «PL:13» → суббота, 15:00.
     * Туры без подходящих матчей в starts тоже есть — по ним тур подборки узнаёт себя.
     */
    public record Candidates(List<Pick> picks, Map<String, Instant> starts) {
    }

    /** Ключ тура чемпионата. Без номера тура (кубки) — по дню матча. */
    static String roundKeyOf(String code, Integer matchday, Instant kickoff, ZoneId zone) {
        String league = code == null ? "X" : code;
        return league + ":" + (matchday == null
                ? "d" + LocalDate.ofInstant(kickoff, zone)
                : String.valueOf(matchday));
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
