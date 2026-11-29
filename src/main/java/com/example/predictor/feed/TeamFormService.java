package com.example.predictor.feed;

import com.example.predictor.domain.FootballMatch;
import com.example.predictor.repository.MatchRepository;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Форма команды по нашим же матчам.
 *
 * Источник присылает форму вместе с турнирной таблицей, но не для всех турниров: у кубков
 * и у молодых таблиц это поле пустое. Тогда считаем сами — все сыгранные матчи у нас и так
 * лежат, и по ним видно, кто как идёт.
 */
@Service
public class TeamFormService {

    /** Сколько последних матчей показываем: пять кружков читаются одним взглядом. */
    private static final int DEPTH = 5;

    private final MatchRepository matches;

    public TeamFormService(MatchRepository matches) {
        this.matches = matches;
    }

    /** Сыгранный матч в том виде, в каком он нужен подсчёту формы. */
    public record Played(String home, String away, Integer homeGoals, Integer awayGoals) {
    }

    /**
     * Форма для каждой названной команды: строка вида «WWDLW», свежий матч последним.
     * Команды без сыгранных матчей в ответе просто отсутствуют.
     */
    @Transactional(readOnly = true)
    public Map<String, String> formOf(Collection<String> teams) {
        return formOf(teams, null);
    }

    /**
     * То же, но только по матчам одного турнира. Форма рядом с местом в таблице читается
     * как форма именно в этом турнире, поэтому мешать чемпионат с Лигой чемпионов нельзя:
     * команда может идти второй в лиге и проигрывать в Европе — это разные истории.
     *
     * competitionId=null — считать по всем турнирам, как было.
     */
    @Transactional(readOnly = true)
    public Map<String, String> formOf(Collection<String> teams, Long competitionId) {
        if (teams == null || teams.isEmpty()) {
            return new LinkedHashMap<>();
        }
        List<FootballMatch> found = competitionId == null
                ? matches.findFinishedOf(teams)
                : matches.findFinishedOfIn(teams, competitionId);
        List<Played> played = new ArrayList<>();
        for (FootballMatch m : found) {
            played.add(new Played(m.getHomeTeam(), m.getAwayTeam(), m.getHomeScore(),
                    m.getAwayScore()));
        }
        return build(teams, played);
    }

    /**
     * Форма по номерам команд у источника, а не по названиям.
     *
     * Названия — ненадёжный ключ: в таблице турнира команда может называться «FC
     * Internazionale Milano», а в матче «Inter», и тогда формы просто не находится. Номер
     * у команды один на все запросы источника, поэтому там, где он есть, ищем по нему.
     */
    @Transactional(readOnly = true)
    public Map<Long, String> formOfIds(Collection<Long> teamIds, Long competitionId) {
        if (teamIds == null || teamIds.isEmpty() || competitionId == null) {
            return new LinkedHashMap<>();
        }
        List<PlayedById> played = new ArrayList<>();
        for (FootballMatch m : matches.findFinishedOfIdsIn(teamIds, competitionId)) {
            played.add(new PlayedById(m.getHomeTeamId(), m.getAwayTeamId(), m.getHomeScore(),
                    m.getAwayScore()));
        }
        return buildByIds(teamIds, played);
    }

    /** Сыгранный матч с номерами команд вместо названий. */
    public record PlayedById(Long home, Long away, Integer homeGoals, Integer awayGoals) {
    }

    /** Матчи идут от свежих к старым, поэтому буквы дописываются слева. */
    static Map<Long, String> buildByIds(Collection<Long> teamIds, List<PlayedById> newestFirst) {
        Map<Long, StringBuilder> letters = new HashMap<>();
        for (PlayedById m : newestFirst) {
            addLetterById(letters, teamIds, m.home(), m, true);
            addLetterById(letters, teamIds, m.away(), m, false);
        }
        Map<Long, String> result = new LinkedHashMap<>();
        for (Map.Entry<Long, StringBuilder> e : letters.entrySet()) {
            if (e.getValue().length() > 0) {
                result.put(e.getKey(), e.getValue().toString());
            }
        }
        return result;
    }

    private static void addLetterById(Map<Long, StringBuilder> letters, Collection<Long> teamIds,
                                      Long teamId, PlayedById m, boolean atHome) {
        if (teamId == null || !teamIds.contains(teamId)) {
            return;
        }
        StringBuilder form = letters.computeIfAbsent(teamId, k -> new StringBuilder());
        if (form.length() >= DEPTH) {
            return;
        }
        Character letter = letterOf(m.homeGoals(), m.awayGoals(), atHome);
        if (letter != null) {
            form.insert(0, letter.charValue());
        }
    }

    /** Матчи идут от свежих к старым, поэтому буквы дописываются слева. */
    static Map<String, String> build(Collection<String> teams, List<Played> newestFirst) {
        Map<String, StringBuilder> letters = new HashMap<>();
        for (Played m : newestFirst) {
            addLetter(letters, teams, m.home(), m, true);
            addLetter(letters, teams, m.away(), m, false);
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, StringBuilder> e : letters.entrySet()) {
            if (e.getValue().length() > 0) {
                result.put(e.getKey(), e.getValue().toString());
            }
        }
        return result;
    }

    private static void addLetter(Map<String, StringBuilder> letters, Collection<String> teams,
                                  String team, Played m, boolean atHome) {
        if (team == null || !teams.contains(team)) {
            return;
        }
        StringBuilder form = letters.computeIfAbsent(team, k -> new StringBuilder());
        if (form.length() >= DEPTH) {
            return;
        }
        Character letter = letterOf(m.homeGoals(), m.awayGoals(), atHome);
        if (letter != null) {
            form.insert(0, letter.charValue());
        }
    }

    /** W — выигрыш команды, D — ничья, L — поражение. null: счёта нет, матч не считается. */
    private static Character letterOf(Integer homeGoals, Integer awayGoals, boolean atHome) {
        if (homeGoals == null || awayGoals == null) {
            return null;
        }
        if (homeGoals.equals(awayGoals)) {
            return 'D';
        }
        boolean homeWon = homeGoals > awayGoals;
        return homeWon == atHome ? 'W' : 'L';
    }
}
