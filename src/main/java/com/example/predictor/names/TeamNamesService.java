package com.example.predictor.names;

import com.example.predictor.domain.AppUser;
import com.example.predictor.domain.FriendGroup;
import com.example.predictor.domain.TeamName;
import com.example.predictor.group.GroupAccess;
import com.example.predictor.group.GroupAccess.Membership;
import com.example.predictor.repository.MatchRepository;
import com.example.predictor.repository.TeamNameRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.Map;
import java.util.List;

/**
 * Русские названия команд. Источник присылает их латиницей, а в приложении удобнее читать
 * по-русски. Словарь общий для всех групп и пополняется участниками: владелец группы выбирает
 * оригинальное название из списка команд, которые встречаются в матчах, и вводит русское.
 * Показывать русские названия или оригинальные — настройка группы.
 */
@Service
public class TeamNamesService {

    /** Одна строка словаря. inMatches=false: команда встречается только в таблице турнира. */
    public record TeamNameItem(String original, String russian, boolean inMatches,
                               /** «Сборные», страна клуба («Англия») или «Другие клубы». */
                               String section, boolean national) {
        public TeamNameItem(String original, String russian, boolean inMatches) {
            this(original, russian, inMatches, null, false);
        }
    }

    /** Команда у источника: номер и название под этим номером. */
    public record NamedTeam(Long id, String name) {
    }

    /** Экран словаря. canEdit=true: это владелец группы. */
    public record TeamNamesView(boolean canEdit, boolean useRussianNames, int translated,
                                int missing, List<TeamNameItem> teams, String note) {
    }

    public record SaveResult(String original, String russian, String message) {
    }

    private final GroupAccess access;
    private final TeamNameRepository names;
    private final MatchRepository matches;
    private final com.example.predictor.repository.StandingRowRepository standings;
    private final com.example.predictor.repository.CompetitionRepository competitions;
    private final com.example.predictor.repository.TeamRepository catalog;

    public TeamNamesService(GroupAccess access, TeamNameRepository names, MatchRepository matches,
                            com.example.predictor.repository.StandingRowRepository standings,
                            com.example.predictor.repository.CompetitionRepository competitions,
                            com.example.predictor.repository.TeamRepository catalog) {
        this.competitions = competitions;
        this.catalog = catalog;
        this.access = access;
        this.names = names;
        this.matches = matches;
        this.standings = standings;
    }

    // ------------------------------------------------------------------ для остальных сервисов

    /** Словарь для показа названий в группе (с учётом её настройки). */
    @Transactional(readOnly = true)
    public TeamNameMap mapFor(FriendGroup group) {
        return map(group.isUseRussianNames());
    }

    /** Словарь без учёта настройки группы: русские названия, если они есть. */
    @Transactional(readOnly = true)
    public TeamNameMap map(boolean useRussian) {
        Map<String, String> pairs = new HashMap<>();
        for (TeamName t : names.findAll()) {
            pairs.put(t.getOriginal(), t.getRussian());
        }
        return TeamNameMap.of(pairs, useRussian);
    }

    // ------------------------------------------------------------------ экран словаря

    @Transactional(readOnly = true)
    public TeamNamesView view(AppUser user, Long groupId) {
        Membership ms = access.require(user, groupId);
        TeamNameMap dictionary = map(true);

        // Названия берём из матчей и из турнирных таблиц. Раньше были только матчи, и
        // словарь уверял, что всё переведено, пока в таблицах стояли английские и
        // испанские названия: в матчи попадают лишь те команды, чьи игры мы загрузили.
        List<String> fromMatches = new ArrayList<>();
        fromMatches.addAll(matches.findHomeTeamNames(groupId));
        fromMatches.addAll(matches.findAwayTeamNames(groupId));
        // Из таблиц берём только те команды, которых нет в матчах. Один и тот же клуб
        // источник пишет по-разному («Arsenal» в матче, «Arsenal FC» в таблице), и обе
        // строки в словаре заставляли бы переводить клуб дважды. Таблица сама подставит
        // перевод по номеру команды, поэтому здесь нужна только незнакомая половина.
        List<NamedTeam> tableTeams = named(standings.findAllTeamIdsAndNames());
        List<NamedTeam> matchTeams = new ArrayList<>();
        matchTeams.addAll(named(matches.findHomeTeamIdsAndNames()));
        matchTeams.addAll(named(matches.findAwayTeamIdsAndNames()));
        List<String> fromTables = unknownInMatches(tableTeams, matchTeams);

        List<TeamNameItem> teams = withSections(rows(fromMatches, fromTables, dictionary), groupId);
        int translated = 0;
        int missing = 0;
        int missingInTables = 0;
        for (TeamNameItem t : teams) {
            if (t.russian() == null) {
                missing++;
                if (!t.inMatches()) {
                    missingInTables++;
                }
            } else {
                translated++;
            }
        }

        String note;
        if (missing == 0) {
            note = "Все команды из матчей и турнирных таблиц переведены. Названия можно "
                    + "поправить в любой момент.";
        } else if (missingInTables == missing) {
            note = "Остались команды, которые встречаются только в турнирных таблицах: их "
                    + "матчи мы ещё не загружали. Перевод увидят все группы.";
        } else {
            note = "Выберите команду без перевода и впишите русское название. "
                    + "Перевод увидят все группы.";
        }
        return new TeamNamesView(ms.isOwner(), ms.group().isUseRussianNames(), translated, missing,
                teams, note);
    }

    /** Проставить каждой команде раздел: сборные или страна клуба. */
    private List<TeamNameItem> withSections(List<TeamNameItem> teams, Long groupId) {
        Map<Long, com.example.predictor.domain.Competition> byId = new HashMap<>();
        for (com.example.predictor.domain.Competition c : competitions.findAll()) {
            byId.put(c.getId(), c);
        }
        Map<String, java.util.Set<Long>> played = new HashMap<>();
        TeamSections.collect(matches.findHomeTeamCompetitions(groupId), played);
        TeamSections.collect(matches.findAwayTeamCompetitions(groupId), played);
        TeamSections.collect(standings.findTeamNamesAndCompetitions(), played);
        java.util.Set<String> nationals = new java.util.HashSet<>();
        for (com.example.predictor.domain.Team t : catalog.findAll()) {
            if (t.getKind() == com.example.predictor.domain.Team.Kind.NATIONAL) {
                nationals.add(TeamSections.key(t.getName()));
                if (t.getOriginalName() != null) {
                    nationals.add(TeamSections.key(t.getOriginalName()));
                }
            }
        }
        List<TeamNameItem> out = new ArrayList<>(teams.size());
        for (TeamNameItem t : teams) {
            String key = TeamSections.key(t.original());
            List<com.example.predictor.domain.Competition> where = new ArrayList<>();
            for (Long id : played.getOrDefault(key, java.util.Set.of())) {
                com.example.predictor.domain.Competition c = byId.get(id);
                if (c != null) {
                    where.add(c);
                }
            }
            // сначала главные турниры: чемпионат страны важнее «Другого»
            where.sort(Comparator.comparingInt(com.example.predictor.domain.Competition::getSortOrder));
            boolean national = nationals.contains(key)
                    || (t.russian() != null && nationals.contains(TeamSections.key(t.russian())));
            String section = TeamSections.sectionOf(where, national);
            out.add(new TeamNameItem(t.original(), t.russian(), t.inMatches(), section,
                    TeamSections.NATIONAL.equals(section)));
        }
        return out;
    }

    /**
     * Строки экрана словаря: по одной на команду, одинаковые названия в разном регистре
     * считаются одной командой. Сначала те, у кого перевода нет: именно их и нужно заполнить.
     * Пустые названия пропускаются, чтобы кривая запись в базе не ломала экран.
     */
    static List<TeamNameItem> rows(Collection<String> originals, TeamNameMap dictionary) {
        return rows(originals, List.of(), dictionary);
    }

    /**
     * То же, но названия приходят из двух мест: из матчей и из турнирных таблиц. Команды
     * из матчей важнее — их названия видно в прогнозах, — поэтому среди непереведённых
     * они идут первыми, а «только в таблице» помечается отдельно.
     */
    static List<TeamNameItem> rows(Collection<String> fromMatches, Collection<String> fromTables,
                                   TeamNameMap dictionary) {
        Map<String, String> unique = new LinkedHashMap<>();
        Map<String, Boolean> inMatches = new LinkedHashMap<>();
        collect(fromMatches, true, unique, inMatches);
        collect(fromTables, false, unique, inMatches);

        List<TeamNameItem> teams = new ArrayList<>();
        for (Map.Entry<String, String> e : unique.entrySet()) {
            String original = e.getValue();
            teams.add(new TeamNameItem(original, dictionary.russianOf(original),
                    Boolean.TRUE.equals(inMatches.get(e.getKey()))));
        }
        teams.sort(Comparator.comparing((TeamNameItem t) -> t.russian() != null)
                .thenComparing(t -> !t.inMatches())
                .thenComparing(TeamNameItem::original, String.CASE_INSENSITIVE_ORDER));
        return teams;
    }

    /** Пары из базы приходят массивами: номер и название. */
    static List<NamedTeam> named(List<Object[]> pairs) {
        List<NamedTeam> teams = new ArrayList<>();
        if (pairs == null) {
            return teams;
        }
        for (Object[] pair : pairs) {
            if (pair == null || pair.length < 2) {
                continue;
            }
            Long id = pair[0] instanceof Number n ? n.longValue() : null;
            String name = pair[1] == null ? null : pair[1].toString();
            teams.add(new NamedTeam(id, name));
        }
        return teams;
    }

    /**
     * Команды из таблиц, которых нет в матчах. «Нет» — значит не нашлось ни по номеру,
     * ни по названию: номер надёжнее, но у ручных матчей его не бывает.
     */
    static List<String> unknownInMatches(Collection<NamedTeam> tables,
                                         Collection<NamedTeam> inMatches) {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        java.util.Set<String> keys = new java.util.HashSet<>();
        for (NamedTeam t : inMatches) {
            if (t.id() != null) {
                ids.add(t.id());
            }
            if (t.name() != null && !t.name().isBlank()) {
                keys.add(TeamNameMap.key(t.name()));
            }
        }
        List<String> rest = new ArrayList<>();
        for (NamedTeam t : tables) {
            if (t.name() == null || t.name().isBlank()) {
                continue;
            }
            if (t.id() != null && ids.contains(t.id())) {
                continue;
            }
            if (keys.contains(TeamNameMap.key(t.name()))) {
                continue;
            }
            rest.add(t.name());
        }
        return rest;
    }

    private static void collect(Collection<String> originals, boolean matched,
                                Map<String, String> unique, Map<String, Boolean> inMatches) {
        if (originals == null) {
            return;
        }
        for (String original : originals) {
            if (original == null || original.isBlank()) {
                continue;
            }
            String key = TeamNameMap.key(original);
            unique.putIfAbsent(key, original.trim());
            inMatches.merge(key, matched, (a, b) -> a || b);
        }
    }

    /** Добавляет или меняет русское название. Оригинал — как он приходит от источника. */
    @Transactional
    public SaveResult save(AppUser user, Long groupId, String original, String russian) {
        Membership ms = access.require(user, groupId);
        requireOwner(ms);
        String from = original == null ? "" : original.trim();
        String to = russian == null ? "" : russian.trim();
        if (from.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Укажите, какое название переводим");
        }
        if (to.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Укажите русское название");
        }
        if (from.length() > 100 || to.length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Название длиннее 100 символов");
        }
        Instant now = Instant.now();
        TeamName entry = names.findByOriginal(from).orElse(null);
        if (entry == null) {
            names.save(new TeamName(from, to, user.getId(), now));
            return new SaveResult(from, to, "Название добавлено в словарь: " + from + " → " + to);
        }
        entry.rename(to, user.getId(), now);
        names.save(entry);
        return new SaveResult(entry.getOriginal(), to, "Название изменено: " + from + " → " + to);
    }

    /** Убирает перевод: команда снова показывается так, как её присылает источник. */
    @Transactional
    public SaveResult remove(AppUser user, Long groupId, String original) {
        Membership ms = access.require(user, groupId);
        requireOwner(ms);
        String from = original == null ? "" : original.trim();
        TeamName entry = names.findByOriginal(from)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Такого названия в словаре нет"));
        names.delete(entry);
        return new SaveResult(entry.getOriginal(), null,
                "Перевод убран: " + entry.getOriginal());
    }

    private static void requireOwner(Membership ms) {
        if (!ms.isOwner()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Словарь названий пополняет владелец группы");
        }
    }
}
