package com.example.predictor.round;

import com.example.predictor.domain.GroupSeason;
import java.time.LocalDate;
import java.util.List;

/**
 * К какому сезону относится тур.
 *
 * Если группа завела свои сезоны, берём их: там человек сам решил, где проходит граница.
 * Если нет — считаем по футбольному календарю: сезон идёт с июля по июнь, поэтому ноябрь
 * 2026-го это «2026/2027», а май 2027-го — он же. Для списка сыгранных туров этого хватает,
 * и настраивать ничего не нужно.
 */
public final class Seasons {

    /** Месяц, с которого начинается новый футбольный сезон. */
    private static final int SEASON_START_MONTH = 7;

    private Seasons() {
    }

    /** Название сезона по дате: «2026/2027». */
    public static String of(LocalDate day) {
        int startYear = day.getMonthValue() >= SEASON_START_MONTH ? day.getYear() : day.getYear() - 1;
        return startYear + "/" + (startYear + 1);
    }

    /**
     * Название сезона с оглядкой на сезоны группы. Список должен идти по возрастанию даты
     * начала; сезон длится до начала следующего.
     */
    public static String of(LocalDate day, List<GroupSeason> groupSeasons) {
        if (groupSeasons == null || groupSeasons.isEmpty()) {
            return of(day);
        }
        GroupSeason found = null;
        for (GroupSeason season : groupSeasons) {
            if (!day.isBefore(season.getStartWeek())) {
                found = season;
            }
        }
        // тур старше первого сезона группы: подписываем по календарю, прятать его незачем
        return found == null ? of(day) : found.getName();
    }
}
