package com.example.predictor.round;

import com.example.predictor.common.AppTime;
import com.example.predictor.domain.AppUser;
import com.example.predictor.domain.Competition;
import com.example.predictor.domain.FootballMatch;
import com.example.predictor.domain.FriendGroup;
import com.example.predictor.domain.RoundMatch;
import com.example.predictor.group.GroupAccess;
import com.example.predictor.group.GroupAccess.Membership;
import com.example.predictor.group.RulesService;
import com.example.predictor.group.RulesService.Rules;
import com.example.predictor.names.TeamNameMap;
import com.example.predictor.names.TeamNamesService;
import com.example.predictor.repository.CompetitionRepository;
import com.example.predictor.repository.MatchRepository;
import com.example.predictor.repository.PredictionRepository;
import com.example.predictor.repository.RoundMatchRepository;
import com.example.predictor.round.SelectionDtos.*;
import com.example.predictor.standings.RoundWeeks;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Отбор матчей в тур. Владелец группы заходит в турнир, отмечает интересные матчи — и только они
 * попадают в тур. Матчи турниров, которых нет в бесплатном тарифе football-data.org (Лига Европы,
 * чемпионат России, сборные), владелец добавляет руками и сам вводит их счёт.
 */
@Service
public class MatchSelectionService {

    private final GroupAccess access;
    private final RulesService rulesService;
    private final CompetitionRepository competitions;
    private final MatchRepository matches;
    private final RoundMatchRepository selection;
    private final com.example.predictor.repository.GroupRoundRepository rounds;
    private final com.example.predictor.repository.RoundResultRepository finishedRounds;
    private final com.example.predictor.repository.RoundJokerRepository jokers;
    private final RoundFinalizer finalizer;
    private final PredictionRepository predictions;
    private final AppTime time;
    private final TeamNamesService teamNames;
    private final com.example.predictor.repository.GroupAutoCompetitionRepository autos;
    private final AutoSelectionService autoSelection;
    private final com.example.predictor.names.TeamCatalogService catalog;

    public MatchSelectionService(GroupAccess access, RulesService rulesService,
                                 CompetitionRepository competitions, MatchRepository matches,
                                 RoundMatchRepository selection, PredictionRepository predictions,
                                 AppTime time, TeamNamesService teamNames,
                                 com.example.predictor.repository.GroupAutoCompetitionRepository autos,
                                 AutoSelectionService autoSelection,
                                 com.example.predictor.names.TeamCatalogService catalog,
                                com.example.predictor.repository.GroupRoundRepository rounds,
                                com.example.predictor.repository.RoundResultRepository finishedRounds,
                                com.example.predictor.repository.RoundJokerRepository jokers,
                                RoundFinalizer finalizer) {
        this.jokers = jokers;
        this.finalizer = finalizer;
        this.catalog = catalog;
        this.autos = autos;
        this.autoSelection = autoSelection;
        this.teamNames = teamNames;
        this.access = access;
        this.rulesService = rulesService;
        this.competitions = competitions;
        this.matches = matches;
        this.selection = selection;
        this.rounds = rounds;
        this.finishedRounds = finishedRounds;
        this.predictions = predictions;
        this.time = time;
    }

    // ------------------------------------------------------------------ просмотр

    @Transactional(readOnly = true)
    public List<CompetitionDto> competitions(AppUser user, Long groupId) {
        access.require(user, groupId);
        Set<Long> auto = autoIds(groupId);
        return competitions.findByEnabledTrueOrderBySortOrderAscNameAsc().stream()
                .map(c -> toDto(c, auto))
                .toList();
    }

    /**
     * Матчи турнира, которые можно отобрать в тур.
     *
     * Показываются все матчи турнира до конца окна прогнозов, а не одной недели: тур Лиги
     * чемпионов идёт со вторника по четверг, тур Англии — с субботы по понедельник, и делить
     * их по календарным неделям было неудобно. Отметки относятся к выбранному туру; матч,
     * занятый соседним туром, виден, но взять его нельзя — он живёт ровно в одном туре.
     *
     * Смотреть может любой участник, менять состав тура — только тот, кто его собирает.
     */
    @Transactional(readOnly = true)
    public SelectionView selectable(AppUser user, Long groupId, LocalDate roundKey,
                                    Long competitionId) {
        Membership ms = access.require(user, groupId);
        FriendGroup group = ms.group();
        LocalDate key = roundKey == null ? firstFreeKey(groupId) : roundKey;
        LocalDate from = time.currentWeek();
        LocalDate to = time.lastPredictableWeek().plusDays(6);

        List<Competition> all = competitions.findByEnabledTrueOrderBySortOrderAscNameAsc();
        if (all.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Список турниров пуст");
        }
        Competition chosen = null;
        for (Competition c : all) {
            if (competitionId == null || c.getId().equals(competitionId)) {
                chosen = c;
                break;
            }
        }
        if (chosen == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Турнир не найден");
        }

        List<RoundMatch> selected = selection.findByGroupIdAndRoundWeek(groupId, key);
        Set<Long> selectedIds = new HashSet<>();
        for (RoundMatch rm : selected) {
            selectedIds.add(rm.getMatchId());
        }
        // матчи, занятые другими турами группы
        Set<Long> takenElsewhere = new HashSet<>();
        for (RoundMatch rm : selection.findByGroupIdAndRoundWeekBetween(groupId,
                from.minusWeeks(4), to.plusWeeks(4))) {
            if (!rm.getRoundWeek().equals(key)) {
                takenElsewhere.add(rm.getMatchId());
            }
        }

        List<FootballMatch> list = matches.findForSelection(chosen.getId(), groupId, from, to);
        Set<Long> predicted = list.isEmpty() ? Set.of()
                : new HashSet<>(predictions.findPredictedMatchIds(groupId, ids(list)));

        Rules rules = rulesService.rulesFor(group, key);
        TeamNameMap names = teamNames.mapFor(group);
        Instant now = Instant.now();
        List<SelectableMatch> views = new ArrayList<>();
        for (FootballMatch m : list) {
            Instant lockAt = rules.lockAt(m.getKickoffAt());
            views.add(new SelectableMatch(m.getId(), names.display(m.getHomeTeam()),
                    names.display(m.getAwayTeam()), m.getHomeCrest(), m.getAwayCrest(),
                    m.getKickoffAt(),
                    lockAt, StageLabels.of(m.getStage()), m.getMatchday(), m.getStatus(), m.isManual(),
                    selectedIds.contains(m.getId()),
                    RevealPolicy.locked(now, lockAt, m.getStatus()),
                    predicted.contains(m.getId()), m.getHomeScore(), m.getAwayScore(),
                    takenElsewhere.contains(m.getId())));
        }

        String note = chosen.isSynced()
                ? "Отметьте матчи, на которые делаем прогнозы. Матч, на который уже есть прогнозы, "
                + "убрать из тура нельзя."
                : "Матчи этого турнира добавляются вручную: укажите команды и время начала, "
                + "а после игры введите счёт.";
        Set<Long> auto = autoIds(groupId);
        com.example.predictor.domain.GroupRound round =
                rounds.findByGroupIdAndRoundKey(groupId, key).orElse(null);
        return new SelectionView(chosen.getId(), GroupAccess.canSelectMatches(ms), !chosen.isSynced(),
                auto.contains(chosen.getId()), selected.size(),
                all.stream().map(c -> toDto(c, auto)).toList(), views, note,
                key, round == null ? null : round.getTitle(),
                round != null && round.isFriendly(), round != null && round.isCancelled(),
                roundOptions(groupId),
                roundMatches(groupId, selectedIds, names));
    }

    /**
     * Весь состав тура, из всех турниров сразу. На экране видно только матчи выбранного
     * турнира, а переносить приходится тур целиком или выборочно — значит нужен полный
     * список, иначе половина состава была бы не видна.
     */
    private List<SelectionDtos.RoundMatchItem> roundMatches(Long groupId, Set<Long> selectedIds,
                                                            TeamNameMap names) {
        if (selectedIds.isEmpty()) {
            return List.of();
        }
        List<FootballMatch> list = matches.findAllById(selectedIds);
        Set<Long> predicted = new HashSet<>(predictions.findPredictedMatchIds(groupId,
                ids(list)));
        List<SelectionDtos.RoundMatchItem> items = new ArrayList<>();
        for (FootballMatch m : list) {
            items.add(new SelectionDtos.RoundMatchItem(m.getId(), names.display(m.getHomeTeam()),
                    names.display(m.getAwayTeam()), m.getKickoffAt(),
                    m.getCompetition() == null ? null : m.getCompetition().getShortName(),
                    predicted.contains(m.getId())));
        }
        items.sort(java.util.Comparator.comparing(SelectionDtos.RoundMatchItem::kickoffAt,
                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())));
        return items;
    }

    // ------------------------------------------------------------------ состав тура

    /** Добавляет матчи в первый тур их недели. */
    @Transactional
    public SelectionResult add(AppUser user, Long groupId, List<Long> matchIds) {
        return add(user, groupId, matchIds, null);
    }

    /**
     * Добавляет матчи в указанный тур. Тур не указан — первый тур недели самого матча, как
     * было до появления нескольких туров в неделе.
     */
    @Transactional
    public SelectionResult add(AppUser user, Long groupId, List<Long> matchIds, LocalDate roundKey) {
        Membership ms = access.require(user, groupId);
        requireSelector(ms);
        LocalDate last = time.lastPredictableWeek();
        LocalDate first = time.currentWeek();
        TeamNameMap teamLabels = teamNames.mapFor(ms.group());
        Instant now = Instant.now();

        int added = 0;
        int lockedSkipped = 0;
        LocalDate week = null;
        for (Long matchId : new ArrayList<>(new java.util.LinkedHashSet<>(matchIds))) {
            FootballMatch m = matches.findById(matchId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Матч не найден"));
            if (m.getOwnerGroupId() != null && !m.getOwnerGroupId().equals(groupId)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Матч не найден");
            }
            String title = teamLabels.display(m.getHomeTeam()) + " — "
                    + teamLabels.display(m.getAwayTeam());
            fail(SelectionRules.checkWeek(title, m.getRoundWeek(), first, last));
            // Тур больше не привязан к неделе: в один тур можно сложить матчи любых дней.
            // Так тур Лиги чемпионов со вторника по четверг и тур Англии с субботы по
            // понедельник остаются каждый одним туром, как их и считают болельщики.
            week = roundKey == null ? m.getRoundWeek() : roundKey;
            Rules rules = rulesService.rulesFor(ms.group(), week);
            if (RevealPolicy.locked(now, rules.lockAt(m.getKickoffAt()), m.getStatus())) {
                // «Выбрать все» может задеть матч, приём на который только что закрылся:
                // пропускаем его, а остальные добавляем
                lockedSkipped++;
                continue;
            }
            if (selection.findByGroupIdAndMatchId(groupId, matchId).isPresent()) {
                continue; // уже в туре
            }
            ensureRound(groupId, week, user.getId(), now);
            selection.save(new RoundMatch(groupId, week, matchId, user.getId(), now));
            added++;
        }
        if (added == 0 && lockedSkipped > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Приём прогнозов на эти матчи уже закрыт, добавить их в тур нельзя");
        }
        int total = week == null ? 0 : selection.findByGroupIdAndRoundWeek(groupId, week).size();
        String message = added == 0
                ? "Эти матчи уже в туре"
                : "Матчей добавлено в тур: " + added
                  + (lockedSkipped > 0 ? ". Пропущено, приём уже закрыт: " + lockedSkipped : "");
        return new SelectionResult(total, added, message);
    }

    /** Убирает матч из тура. Если на него уже есть прогнозы, убрать нельзя. */
    @Transactional
    public SelectionResult remove(AppUser user, Long groupId, Long matchId) {
        Membership ms = access.require(user, groupId);
        requireSelector(ms);
        RoundMatch rm = selection.findByGroupIdAndMatchId(groupId, matchId).orElse(null);
        fail(SelectionRules.canRemove(rm != null,
                rm != null && predictions.existsForMatch(groupId, matchId)));
        LocalDate week = rm.getRoundWeek();
        selection.delete(rm);
        return new SelectionResult(selection.findByGroupIdAndRoundWeek(groupId, week).size(), 1,
                "Матч убран из тура");
    }

    // ------------------------------------------------------------------ туры недели

    /**
     * Новый тур: Лига чемпионов отдельным зачётом, чемпионаты другим.
     *
     * Сколько туров и когда — дело группы: ни недели, ни ограничения на их число больше нет.
     * Ключом служит первый свободный день, но участник его не видит: тур подписан своими
     * матчами и названием, если его задали.
     */
    @Transactional
    public SelectionDtos.RoundInfo createRound(AppUser user, Long groupId, String title,
                                               boolean friendly) {
        Membership ms = access.require(user, groupId);
        requireSelector(ms);
        LocalDate key = firstFreeKey(groupId);
        String clean = clean(title);
        rounds.save(new com.example.predictor.domain.GroupRound(groupId, key, clean, friendly,
                Instant.now(), user.getId()));
        return new SelectionDtos.RoundInfo(key, clean, friendly,
                friendly
                        ? "Товарищеский тур создан: победитель будет, а шаурмы никто не должен."
                        : "Тур создан. Отметьте матчи, которые в него войдут.");
    }

    /**
     * Свободный день для ключа нового тура. Ключ — служебная метка, и его смысл только в
     * том, чтобы не совпасть с другим туром этой группы; показываются же даты матчей.
     */
    private LocalDate firstFreeKey(Long groupId) {
        LocalDate day = LocalDate.now(time.zone());
        for (int i = 0; i < 400; i++) {
            if (!rounds.existsByGroupIdAndRoundKey(groupId, day)
                    && selection.findByGroupIdAndRoundWeek(groupId, day).isEmpty()) {
                return day;
            }
            day = day.plusDays(1);
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Не нашлось свободного дня для нового тура");
    }

    /** Переименовать тур: пустое название — снова по датам матчей. */
    @Transactional
    public SelectionDtos.RoundInfo renameRound(AppUser user, Long groupId, LocalDate roundKey,
                                               String title) {
        Membership ms = access.require(user, groupId);
        requireSelector(ms);
        com.example.predictor.domain.GroupRound round = rounds
                .findByGroupIdAndRoundKey(groupId, roundKey)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Тур не найден"));
        String clean = clean(title);
        round.rename(clean);
        return new SelectionDtos.RoundInfo(roundKey, clean,
                round.isFriendly(), clean == null ? "Название убрано" : "Название сохранено");
    }

    /**
     * Перенести все матчи тура в другой тур вместе с прогнозами.
     *
     * Нужно, когда один и тот же набор матчей разъехался на две карточки: убрать матч, на
     * который уже сделан прогноз, нельзя — и слить туры было нечем. Прогноз привязан к
     * матчу, а не к туру, поэтому при переносе он остаётся на месте: человеку ничего
     * заново вводить не придётся.
     */
    @Transactional
    public SelectionDtos.RoundInfo moveRound(AppUser user, Long groupId, LocalDate roundKey,
                                             LocalDate targetKey, List<Long> matchIds) {
        Membership ms = access.require(user, groupId);
        requireSelector(ms);
        if (roundKey.equals(targetKey)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Это тот же самый тур");
        }
        // Записи о туре может и не быть: тур живёт, пока в нём есть матчи, а отдельная
        // строка заводится только при названии или автосоставе. Поэтому и источник, и
        // цель ищем по матчам, а запись — лишь если она есть.
        com.example.predictor.domain.GroupRound source =
                rounds.findByGroupIdAndRoundKey(groupId, roundKey).orElse(null);
        com.example.predictor.domain.GroupRound target =
                rounds.findByGroupIdAndRoundKey(groupId, targetKey).orElse(null);
        if (finishedRounds.existsByGroupIdAndRoundWeek(groupId, roundKey)
                || finishedRounds.existsByGroupIdAndRoundWeek(groupId, targetKey)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Итоги одного из туров уже подведены: переносить матчи поздно");
        }
        List<RoundMatch> inRound = selection.findByGroupIdAndRoundWeek(groupId, roundKey);
        if (inRound.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "В этом туре нет матчей");
        }
        // пустой список — переносим весь состав: так кнопка работает в один шаг
        List<RoundMatch> moving = new ArrayList<>();
        for (RoundMatch row : inRound) {
            if (matchIds == null || matchIds.isEmpty() || matchIds.contains(row.getMatchId())) {
                moving.add(row);
            }
        }
        if (moving.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Ни один из отмеченных матчей в этом туре не найден");
        }
        if (target == null && selection.findByGroupIdAndRoundWeek(groupId, targetKey).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Тур, куда переносим, не найден");
        }
        for (RoundMatch row : moving) {
            row.moveTo(targetKey);
        }
        selection.saveAll(moving);
        // Джокер отмечается на тур: матч уехал в другой — отметка в прежнем туре
        // повисла бы ни на чём, поэтому её убираем, а люди отметят заново.
        List<Long> movedIds = moving.stream().map(RoundMatch::getMatchId).toList();
        for (com.example.predictor.domain.RoundJoker joker
                : jokers.findByGroupIdAndRoundWeek(groupId, roundKey)) {
            if (movedIds.contains(joker.getMatchId())) {
                jokers.delete(joker);
            }
        }
        // Запись тура убираем, только если он опустел: при выборочном переносе прежний
        // тур остаётся жить со своими матчами и названием.
        if (source != null && moving.size() == inRound.size()) {
            rounds.delete(source);
        }
        String title = target == null ? null : target.getTitle();
        return new SelectionDtos.RoundInfo(targetKey, title, target != null && target.isFriendly(),
                "Перенесено матчей: " + moving.size() + ", прогнозы остались при них"
                        + (moving.size() == inRound.size() ? ". Пустой тур удалён" : ""));
    }

    /**
     * Аннулировать тур или вернуть его в зачёт.
     *
     * Тур собрался по ошибке, а прогнозы в нём уже сдали и итоги подвелись — удалять
     * такое нельзя: прогнозы настоящие. Поэтому тур остаётся, но его итоги снимаются с
     * зачёта сезона, долги по шаурме этого тура отменяются, и подводиться заново он не
     * будет, пока отметку не снимут. Снимут — ближайший подсчёт посчитает тур обычным
     * порядком.
     */
    @Transactional
    public SelectionDtos.RoundInfo setCancelled(AppUser user, Long groupId, LocalDate roundKey,
                                                boolean cancelled) {
        Membership ms = access.require(user, groupId);
        access.requireOwner(user, groupId);
        com.example.predictor.domain.GroupRound round =
                rounds.findByGroupIdAndRoundKey(groupId, roundKey).orElse(null);
        if (round == null) {
            if (selection.findByGroupIdAndRoundWeek(groupId, roundKey).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Тур не найден");
            }
            // записи о туре не было: заводим её, иначе отметку негде хранить
            round = rounds.save(new com.example.predictor.domain.GroupRound(groupId, roundKey,
                    null, false, Instant.now(), user.getId()));
        }
        round.setCancelled(cancelled);
        rounds.save(round);

        if (!cancelled) {
            // итоги подводим тут же: ждать получаса до ближайшего подсчёта, глядя на
            // тур без итогов, — то же самое, что считать возврат не сработавшим
            String back = finalizer.recountInPlace(groupId, roundKey)
                    ? "Тур снова в зачёте, итоги подведены заново"
                    : "Тур снова в зачёте: итоги подведутся, когда матчи будут сыграны";
            return new SelectionDtos.RoundInfo(roundKey, round.getTitle(), round.isFriendly(), back);
        }
        int dropped = finalizer.dropResults(groupId, roundKey);
        String message = dropped > 0
                ? "Тур аннулирован, итоги сняты с зачёта (строк: " + dropped + "). "
                        + "Прогнозы остались на месте"
                : "Тур аннулирован: в зачёт он не пойдёт. Прогнозы остались на месте";
        return new SelectionDtos.RoundInfo(roundKey, round.getTitle(), round.isFriendly(), message);
    }

    /**
     * Аннулировать отдельный матч тура или вернуть его в зачёт.
     *
     * Матч остаётся в составе и прогнозы на него тоже — просто перестаёт считаться. Если
     * итоги тура уже подведены, они сразу пересчитываются без этого матча: иначе в зачёте
     * остались бы баллы, которых больше нет.
     */
    @Transactional
    public SelectionDtos.RoundInfo setMatchCancelled(AppUser user, Long groupId,
                                                     LocalDate roundKey, Long matchId,
                                                     boolean cancelled) {
        access.require(user, groupId);
        access.requireOwner(user, groupId);
        RoundMatch row = selection.findByGroupIdAndRoundWeek(groupId, roundKey).stream()
                .filter(rm -> rm.getMatchId().equals(matchId))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Этого матча в туре нет"));
        row.setCancelled(cancelled);
        selection.save(row);

        String tail = "";
        if (finishedRounds.existsByGroupIdAndRoundWeek(groupId, roundKey)) {
            // итоги уже подведены: пересчитываем их тут же, без ожидания получаса
            tail = finalizer.recountInPlace(groupId, roundKey)
                    ? ". Итоги тура пересчитаны"
                    : ". Считать в туре больше нечего, итоги сняты";
        }
        com.example.predictor.domain.GroupRound round =
                rounds.findByGroupIdAndRoundKey(groupId, roundKey).orElse(null);
        return new SelectionDtos.RoundInfo(roundKey, round == null ? null : round.getTitle(),
                round != null && round.isFriendly(),
                (cancelled ? "Матч аннулирован: в баллы он не идёт" : "Матч снова в зачёте")
                        + tail);
    }

    /**
     * Удалить пустой тур.
     *
     * Нужен, когда тур завёлся лишним: автосостав однажды создал вторую карточку на те же
     * дни, и убрать её было нечем. Удаляется только пустой: пока в туре есть матчи, их
     * убирают по одному — так не потерять прогноз случайным нажатием.
     */
    @Transactional
    public SelectionDtos.RoundInfo deleteRound(AppUser user, Long groupId, LocalDate roundKey) {
        Membership ms = access.require(user, groupId);
        requireSelector(ms);
        com.example.predictor.domain.GroupRound round =
                rounds.findByGroupIdAndRoundKey(groupId, roundKey).orElse(null);
        if (!selection.findByGroupIdAndRoundWeek(groupId, roundKey).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "В туре есть матчи: сначала уберите их, и тур можно будет удалить");
        }
        if (finishedRounds.existsByGroupIdAndRoundWeek(groupId, roundKey)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Итоги этого тура уже подведены: удалять его нельзя");
        }
        if (round != null) {
            rounds.delete(round);
        }
        // без матчей и без записи тура попросту нет: считаем, что удалять уже нечего
        return new SelectionDtos.RoundInfo(roundKey, null,
                round != null && round.isFriendly(), "Тур удалён");
    }

    /**
     * Переключить тур между игрой на шаурму и товарищеским. Пока итоги не подведены:
     * после них долги уже записаны, и менять правила задним числом нечестно.
     */
    @Transactional
    public SelectionDtos.RoundInfo setFriendly(AppUser user, Long groupId, LocalDate roundKey,
                                               boolean friendly) {
        Membership ms = access.require(user, groupId);
        requireSelector(ms);
        com.example.predictor.domain.GroupRound round = rounds
                .findByGroupIdAndRoundKey(groupId, roundKey)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Тур не найден"));
        if (finishedRounds.existsByGroupIdAndRoundWeek(groupId, roundKey)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Итоги тура уже подведены, менять правила задним числом поздно");
        }
        round.setFriendly(friendly);
        return new SelectionDtos.RoundInfo(roundKey, round.getTitle(), friendly,
                friendly
                        ? "Товарищеский тур: победителя посчитаем, шаурму — нет"
                        : "Играем на шаурму: проигравший кормит победителя");
    }

    /**
     * Туры, в которые можно положить матчи: идущие и будущие, с их матчами. Прошедшие не
     * показываем — состав сыгранного тура уже не меняют.
     */
    private List<SelectionDtos.RoundOption> roundOptions(Long groupId) {
        LocalDate from = time.currentWeek();
        LocalDate to = time.lastPredictableWeek().plusDays(6);
        Map<LocalDate, List<Long>> matchesOf = new java.util.TreeMap<>();
        for (RoundMatch rm : selection.findByGroupIdAndRoundWeekBetween(groupId, from, to)) {
            matchesOf.computeIfAbsent(rm.getRoundWeek(), k -> new ArrayList<>()).add(rm.getMatchId());
        }
        java.util.TreeSet<LocalDate> keys = new java.util.TreeSet<>(matchesOf.keySet());
        for (com.example.predictor.domain.GroupRound round
                : rounds.findByGroupIdAndRoundKeyBetweenOrderByRoundKeyAsc(groupId, from, to)) {
            keys.add(round.getRoundKey());
        }

        List<SelectionDtos.RoundOption> options = new ArrayList<>();
        for (LocalDate key : keys) {
            List<Long> ids = matchesOf.getOrDefault(key, List.of());
            Instant firstKickoff = null;
            Instant lastKickoff = null;
            for (FootballMatch m : matches.findAllById(ids)) {
                if (firstKickoff == null || m.getKickoffAt().isBefore(firstKickoff)) {
                    firstKickoff = m.getKickoffAt();
                }
                if (lastKickoff == null || m.getKickoffAt().isAfter(lastKickoff)) {
                    lastKickoff = m.getKickoffAt();
                }
            }
            String title = rounds.findByGroupIdAndRoundKey(groupId, key)
                    .map(com.example.predictor.domain.GroupRound::getTitle)
                    .orElse(null);
            boolean friendly = rounds.findByGroupIdAndRoundKey(groupId, key)
                    .map(com.example.predictor.domain.GroupRound::isFriendly).orElse(false);
            options.add(new SelectionDtos.RoundOption(key, title, ids.size(),
                    firstKickoff, lastKickoff, friendly));
        }
        return options;
    }

    /** Тур мог появиться раньше этой таблицы: тогда заводим запись о нём сейчас. */
    private void ensureRound(Long groupId, LocalDate key, Long userId, Instant now) {
        if (!rounds.existsByGroupIdAndRoundKey(groupId, key)) {
            rounds.save(new com.example.predictor.domain.GroupRound(groupId, key, null, false, now,
                    userId));
        }
    }

    private static String clean(String title) {
        if (title == null) {
            return null;
        }
        String trimmed = title.trim();
        return trimmed.isEmpty() ? null : trimmed.substring(0, Math.min(60, trimmed.length()));
    }

    // ------------------------------------------------------------------ ручные матчи

    /** Владелец добавляет матч сам: турнира нет в источнике или матч там не нашёлся. */
    @Transactional
    public ManualMatchResult createManual(AppUser user, Long groupId, ManualMatchRequest request) {
        Membership ms = access.require(user, groupId);
        requireSelector(ms);
        Competition competition = competitions.findById(request.competitionId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Турнир не найден"));

        LocalDate week = RoundWeeks.mondayOf(request.kickoffAt(), time.zone());
        fail(SelectionRules.canPlaceManual(week, time.currentWeek(), time.lastPredictableWeek()));

        // команды либо выбраны из справочника, либо набраны руками (старые версии приложения)
        Picked picked = pick(request);
        fail(SelectionRules.checkTeams(picked.home(), picked.away()));
        String stage = request.stage() == null || request.stage().isBlank()
                ? null : request.stage().trim();

        FootballMatch match = new FootballMatch(competition, groupId, user.getId(),
                picked.home(), picked.away(), request.kickoffAt(), week, stage);
        match.setCrests(picked.homeCrest(), picked.awayCrest());
        matches.save(match);
        matches.flush();
        selection.save(new RoundMatch(groupId, week, match.getId(), user.getId(), Instant.now()));
        return new ManualMatchResult(match.getId(), week, "Матч добавлен в тур");
    }

    /** Правит ручной матч, пока на него нет прогнозов. */
    @Transactional
    public ManualMatchResult editManual(AppUser user, Long groupId, Long matchId,
                                        ManualMatchRequest request) {
        Membership ms = access.require(user, groupId);
        requireSelector(ms);
        FootballMatch match = requireManual(groupId, matchId);
        if (predictions.existsForMatch(groupId, matchId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "На этот матч уже есть прогнозы, менять его нельзя");
        }
        LocalDate week = RoundWeeks.mondayOf(request.kickoffAt(), time.zone());
        fail(SelectionRules.canPlaceManual(week, time.currentWeek(), time.lastPredictableWeek()));
        Picked picked = pick(request);
        fail(SelectionRules.checkTeams(picked.home(), picked.away()));
        Competition competition = competitions.findById(request.competitionId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Турнир не найден"));
        match.setCompetition(competition);
        match.editManual(picked.home(), picked.away(), request.kickoffAt(),
                week, request.stage() == null || request.stage().isBlank() ? null : request.stage().trim());
        match.setCrests(picked.homeCrest(), picked.awayCrest());
        matches.save(match);

        // неделя матча могла измениться: переносим его в нужный тур
        selection.findByGroupIdAndMatchId(groupId, matchId).ifPresent(rm -> {
            if (!rm.getRoundWeek().equals(week)) {
                selection.delete(rm);
                selection.save(new RoundMatch(groupId, week, matchId, user.getId(), Instant.now()));
            }
        });
        return new ManualMatchResult(matchId, week, "Матч изменён");
    }

    /** Владелец вводит счёт ручного матча: из источника он не придёт. */
    @Transactional
    public ManualMatchResult setScore(AppUser user, Long groupId, Long matchId,
                                      ManualScoreRequest request) {
        Membership ms = access.require(user, groupId);
        requireSelector(ms);
        FootballMatch match = requireManual(groupId, matchId);
        Rules rules = rulesService.rulesFor(ms.group(), match.getRoundWeek());
        Instant now = Instant.now();
        boolean locked = RevealPolicy.locked(now, rules.lockAt(match.getKickoffAt()), match.getStatus());
        fail(SelectionRules.checkManualScore(locked, request.extraHome(), request.extraAway(),
                request.penHome(), request.penAway()));
        match.setManualScore(request.homeScore(), request.awayScore(), request.extraHome(),
                request.extraAway(), request.penHome(), request.penAway());
        // счёт ввёл человек: ждать, пока он «устоится», не нужно
        match.noteSettled(now, true);
        matches.save(match);
        return new ManualMatchResult(matchId, match.getRoundWeek(),
                "Счёт сохранён: " + match.getHomeScore() + ":" + match.getAwayScore());
    }

    /** Матч не состоялся: убираем его из подсчёта, не удаляя прогнозы. */
    @Transactional
    public ManualMatchResult cancelManual(AppUser user, Long groupId, Long matchId) {
        Membership ms = access.require(user, groupId);
        requireSelector(ms);
        FootballMatch match = requireManual(groupId, matchId);
        match.cancelManual();
        matches.save(match);
        return new ManualMatchResult(matchId, match.getRoundWeek(),
                "Матч отменён и в итогах тура не учитывается");
    }

    // ------------------------------------------------------------------ вспомогательное

    private FootballMatch requireManual(Long groupId, Long matchId) {
        FootballMatch match = matches.findById(matchId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Матч не найден"));
        if (!match.isManual() || !groupId.equals(match.getOwnerGroupId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Так можно менять только матчи, добавленные в этой группе вручную");
        }
        return match;
    }

    /** Превращает причину отказа в ответ API. null значит «всё в порядке». */
    private static void fail(SelectionRules.Problem problem) {
        if (problem != null) {
            throw new ResponseStatusException(HttpStatus.valueOf(problem.status()), problem.message());
        }
    }

    /**
     * Право собирать тур: у владельца всегда, у остальных — как решила группа в настройках.
     * Автосостав турнира остаётся за владельцем: это правило не на один тур, а на все вперёд.
     */
    private static void requireSelector(Membership ms) {
        if (!GroupAccess.canSelectMatches(ms)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, switch (ms.group().getMatchSelection()) {
                case OWNER -> "Состав тура собирает владелец группы";
                case HELPERS -> "Состав тура собирают владелец группы и его помощники";
                case ANYONE -> "Состав тура сейчас менять нельзя";
            });
        }
    }

    private static void requireOwner(Membership ms) {
        if (!ms.isOwner()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Это правило устанавливает владелец группы");
        }
    }

    private static List<Long> ids(List<FootballMatch> list) {
        List<Long> ids = new ArrayList<>(list.size());
        for (FootballMatch m : list) {
            ids.add(m.getId());
        }
        return ids;
    }

    /** Команды матча: названия и эмблемы, откуда бы они ни пришли. */
    private record Picked(String home, String away, String homeCrest, String awayCrest) {
    }

    /**
     * Команда из справочника берётся вместе с эмблемой — набирать название и искать картинку
     * каждый раз не нужно. Если справочник не использовали, остаётся ручной ввод.
     */
    private Picked pick(ManualMatchRequest request) {
        String home = request.homeTeam() == null ? null : request.homeTeam().trim();
        String away = request.awayTeam() == null ? null : request.awayTeam().trim();
        String homeCrest = null;
        String awayCrest = null;
        if (request.homeTeamId() != null) {
            var team = catalog.require(request.homeTeamId());
            home = team.getName();
            homeCrest = catalog.crestOf(team);
        }
        if (request.awayTeamId() != null) {
            var team = catalog.require(request.awayTeamId());
            away = team.getName();
            awayCrest = catalog.crestOf(team);
        }
        if (home == null || home.isBlank() || away == null || away.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Выберите обе команды");
        }
        return new Picked(home, away, homeCrest, awayCrest);
    }

    private static CompetitionDto toDto(Competition c, Set<Long> auto) {
        return new CompetitionDto(c.getId(), c.getCode(), c.getName(), c.getShortName(), c.isSynced(),
                auto.contains(c.getId()));
    }

    private Set<Long> autoIds(Long groupId) {
        Set<Long> ids = new HashSet<>();
        for (var a : autos.findByGroupId(groupId)) {
            ids.add(a.getCompetitionId());
        }
        return ids;
    }

    /**
     * Включает или выключает автосостав турнира: все его матчи попадают в тур сами.
     * При включении матчи ближайших недель добавляются сразу.
     */
    @Transactional
    public SelectionResult setAuto(AppUser user, Long groupId, Long competitionId, boolean enabled) {
        Membership ms = access.require(user, groupId);
        requireOwner(ms);
        Competition competition = competitions.findById(competitionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Турнир не найден"));
        if (!competition.isSynced()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Матчи этого турнира добавляются вручную, автосоставу брать их неоткуда");
        }
        var existing = autos.findByGroupIdAndCompetitionId(groupId, competitionId);
        if (!enabled) {
            existing.ifPresent(autos::delete);
            return new SelectionResult(0, 0, "Автосостав выключен: " + competition.getShortName());
        }
        if (existing.isEmpty()) {
            autos.save(new com.example.predictor.domain.GroupAutoCompetition(groupId, competitionId));
        }
        int added = autoSelection.apply(groupId, competitionId);
        return new SelectionResult(0, added, "Автосостав включён: " + competition.getShortName()
                + ". Матчей добавлено в туры: " + added);
    }

}
