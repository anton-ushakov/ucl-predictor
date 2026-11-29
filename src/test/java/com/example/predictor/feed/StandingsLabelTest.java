package com.example.predictor.feed;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.predictor.names.TeamNameMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Название команды в турнирной таблице.
 *
 * Источник пишет один и тот же клуб по-разному: в матче «Arsenal», в таблице «Arsenal FC».
 * Переводят то написание, которое видно в прогнозах, то есть из матчей, — и таблица должна
 * подхватывать этот перевод, а не показывать латиницу рядом с переведёнными соседями.
 */
class StandingsLabelTest {

    private static final TeamNameMap DICTIONARY = TeamNameMap.of(Map.of(
            "Arsenal", "Арсенал"
    ), true);

    @Test
    void translationOfTheMatchNameIsUsedInTheTable() {
        assertEquals("Арсенал", StandingsService.label(DICTIONARY, "Arsenal FC", "Arsenal"));
    }

    @Test
    void ownTranslationWins() {
        TeamNameMap both = TeamNameMap.of(Map.of(
                "Arsenal", "Арсенал",
                "Arsenal FC", "Арсенал Лондон"
        ), true);
        assertEquals("Арсенал Лондон", StandingsService.label(both, "Arsenal FC", "Arsenal"));
    }

    @Test
    void withoutAnyTranslationTheSourceNameStays() {
        assertEquals("Burnley FC", StandingsService.label(DICTIONARY, "Burnley FC", "Burnley"));
        assertEquals("Burnley FC", StandingsService.label(DICTIONARY, "Burnley FC", null));
    }
}
