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
    public record TeamNameItem(String original, String russian, boolean inMatches) {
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

    public TeamNamesService(GroupAccess access, TeamNameRepository names, MatchRepository matches,
                            com.example.predictor.repository.StandingRowRepository standings) {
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
        List<String> fromTables = standings.findAllTeamNames();

        List<TeamNameItem> teams = rows(fromMatches, fromTables, dictionary);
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
