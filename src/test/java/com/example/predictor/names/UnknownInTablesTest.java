package com.example.predictor.names;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.predictor.names.TeamNamesService.NamedTeam;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Какие команды из турнирных таблиц попадают в словарь.
 *
 * Только незнакомые: клуб, который есть в матчах, переводится там, а таблица подхватит
 * перевод по номеру команды. Иначе один «Арсенал» пришлось бы переводить дважды.
 */
class UnknownInTablesTest {

    @Test
    void teamKnownByIdIsNotRepeated() {
        List<String> rest = TeamNamesService.unknownInMatches(
                List.of(new NamedTeam(57L, "Arsenal FC"), new NamedTeam(328L, "Burnley FC")),
                List.of(new NamedTeam(57L, "Arsenal")));
        assertEquals(List.of("Burnley FC"), rest);
    }

    @Test
    void teamKnownByNameIsNotRepeatedEither() {
        // у ручных матчей номера команды нет, остаётся название
        List<String> rest = TeamNamesService.unknownInMatches(
                List.of(new NamedTeam(null, "Arsenal")),
                List.of(new NamedTeam(null, " arsenal ")));
        assertEquals(List.of(), rest);
    }

    @Test
    void emptyNamesAreSkipped() {
        List<String> rest = TeamNamesService.unknownInMatches(
                List.of(new NamedTeam(1L, null), new NamedTeam(2L, "  ")),
                List.of());
        assertEquals(List.of(), rest);
    }

    @Test
    void pairsFromTheDatabaseBecomeTeams() {
        List<NamedTeam> teams = TeamNamesService.named(List.of(
                new Object[]{57L, "Arsenal"},
                new Object[]{null, "Ручная команда"},
                new Object[]{1L}));
        assertEquals(2, teams.size());
        assertEquals(Long.valueOf(57L), teams.get(0).id());
        assertEquals("Ручная команда", teams.get(1).name());
    }
}
