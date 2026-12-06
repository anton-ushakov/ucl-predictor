package com.example.predictor.names;

import com.example.predictor.domain.Competition;

import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * К какому разделу словаря отнести команду: сборные или клубы, а клубы — по странам.
 *
 * Отдельного поля «страна» у источника мы не храним, поэтому страну узнаём по турниру:
 * клуб из «Премьер-лиги, Англия» — английский. Еврокубки страны не дают: клуб, который
 * встречается только в Лиге чемпионов (например, «Брюгге»), попадает в «Другие клубы».
 */
final class TeamSections {

    static final String NATIONAL = "Сборные";
    static final String OTHER_CLUBS = "Другие клубы";

    private TeamSections() {
    }

    /** Турнир сборных: ЧМ, ЧЕ, Лига наций, отборы и товарищеские. */
    static boolean isNational(Competition c) {
        String code = c.getCode() == null ? "" : c.getCode();
        String name = c.getName() == null ? "" : c.getName().toLowerCase(Locale.ROOT);
        return code.equals("WC") || code.equals("EC")
                || name.contains("сборн") || name.contains("лига наций")
                || name.contains("чемпионат мира") || name.contains("чемпионат европы");
    }

    /**
     * Страна чемпионата: «Премьер-лига, Англия» → «Англия». Еврокубки и «Другое» страны
     * не дают — null.
     */
    static String countryOf(Competition c) {
        if (isNational(c) || c.getName() == null) {
            return null;
        }
        String name = c.getName().trim();
        int comma = name.lastIndexOf(',');
        if (comma >= 0 && comma < name.length() - 1) {
            return name.substring(comma + 1).trim();
        }
        if (name.toLowerCase(Locale.ROOT).startsWith("российская")) {
            return "Россия";
        }
        return null;
    }

    /**
     * Раздел команды по турнирам, где она встречается (в порядке важности турниров).
     * Сборная из справочника команд — тоже сборная, даже если играла в «Другом».
     */
    static String sectionOf(Collection<Competition> competitions, boolean nationalInCatalog) {
        if (nationalInCatalog) {
            return NATIONAL;
        }
        for (Competition c : competitions) {
            if (isNational(c)) {
                return NATIONAL;
            }
        }
        for (Competition c : competitions) {
            String country = countryOf(c);
            if (country != null) {
                return country;
            }
        }
        return OTHER_CLUBS;
    }

    /** Ключ команды: одно название в разном регистре — одна команда. */
    static String key(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    /** Добавить пары «название — номер турнира» из базы в карту. */
    static void collect(Iterable<Object[]> pairs, Map<String, Set<Long>> into) {
        if (pairs == null) {
            return;
        }
        for (Object[] pair : pairs) {
            if (pair == null || pair.length < 2 || !(pair[0] instanceof String name)
                    || !(pair[1] instanceof Long competitionId)) {
                continue;
            }
            into.computeIfAbsent(key(name), k -> new HashSet<>()).add(competitionId);
        }
    }
}
