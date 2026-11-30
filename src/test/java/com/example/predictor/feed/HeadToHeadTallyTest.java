package com.example.predictor.feed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.example.predictor.domain.FootballMatch;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Личные встречи считаются по самим матчам.
 *
 * Сводка источника приходила несходящейся: «встреч 10, побед хозяев 0, ничьих 4, побед
 * гостей 0». Показывать такое нельзя — это читается как поломка. По списку матчей сумма
 * побед и ничьих всегда равна числу встреч.
 */
class HeadToHeadTallyTest {

    private static final long LIVERPOOL = 64L;
    private static final long SUNDERLAND = 71L;

    private static FootballMatch fixture(Long homeId, Long awayId) {
        FootballMatch m = new FootballMatch(1L);
        set(m, "homeTeamId", homeId);
        set(m, "awayTeamId", awayId);
        return m;
    }

    private static void set(Object target, String field, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(field);
            f.setAccessible(true);
            f.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Прошлая встреча: кто играл дома и с каким счётом. */
    private static FeedDtos.Match meeting(long homeId, long awayId, Integer home, Integer away) {
        return new FeedDtos.Match(1L, null, "FINISHED", null, null,
                new FeedDtos.Team(homeId, "дом", null, null),
                new FeedDtos.Team(awayId, "гость", null, null),
                new FeedDtos.Score("REGULAR", new FeedDtos.Goals(home, away), null, null, null));
    }

    @Test
    void winsAreCountedForTheTeamsOfTheComingMatch() {
        // поле в прошлой встрече значения не имеет: считаем победы Ливерпуля и Сандерленда
        ExtraDataSyncService.Tally tally = ExtraDataSyncService.countMeetings(
                fixture(LIVERPOOL, SUNDERLAND),
                List.of(
                        meeting(LIVERPOOL, SUNDERLAND, 3, 0),
                        meeting(SUNDERLAND, LIVERPOOL, 1, 2),
                        meeting(SUNDERLAND, LIVERPOOL, 1, 1),
                        meeting(SUNDERLAND, LIVERPOOL, 2, 0)));

        assertEquals(4, tally.total());
        assertEquals(2, tally.homeWins());
        assertEquals(1, tally.draws());
        assertEquals(1, tally.awayWins());
        assertEquals(10, tally.goals());
    }

    @Test
    void sumAlwaysMatchesTheNumberOfMeetings() {
        ExtraDataSyncService.Tally tally = ExtraDataSyncService.countMeetings(
                fixture(LIVERPOOL, SUNDERLAND),
                List.of(
                        meeting(LIVERPOOL, SUNDERLAND, 0, 0),
                        meeting(LIVERPOOL, SUNDERLAND, 4, 1)));
        assertEquals(tally.total(), tally.homeWins() + tally.draws() + tally.awayWins());
    }

    @Test
    void meetingsWithoutScoreAreSkipped() {
        ExtraDataSyncService.Tally tally = ExtraDataSyncService.countMeetings(
                fixture(LIVERPOOL, SUNDERLAND),
                List.of(
                        meeting(LIVERPOOL, SUNDERLAND, null, null),
                        meeting(LIVERPOOL, SUNDERLAND, 2, 1)));
        assertEquals(1, tally.total());
        assertEquals(1, tally.homeWins());
    }

    @Test
    void strangerInTheListStopsTheCount() {
        // команда сменила номер у источника: лучше не показать ничего, чем показать ложь
        assertNull(ExtraDataSyncService.countMeetings(
                fixture(LIVERPOOL, SUNDERLAND),
                List.of(meeting(999L, SUNDERLAND, 2, 1))));
    }

    @Test
    void emptyListGivesNothing() {
        assertNull(ExtraDataSyncService.countMeetings(fixture(LIVERPOOL, SUNDERLAND), List.of()));
        assertNull(ExtraDataSyncService.countMeetings(fixture(null, null),
                List.of(meeting(LIVERPOOL, SUNDERLAND, 1, 0))));
    }
}
