package com.example.predictor.auth;

import java.util.List;
import java.util.Set;

/**
 * Значки участников: маленькая картинка перед именем, чтобы своих было видно сразу.
 * Набор задан здесь, а не вводится свободно: иначе в именах появится что угодно.
 */
public final class Badges {

    /** Раздел набора: заголовок и значки под ним. */
    public record Group(String title, List<String> badges) {
    }

    /**
     * Значки разложены по смыслу, и разделы видно в приложении: в сплошной сетке из семи
     * десятков картинок нужную не находили — искали глазами по всей странице.
     */
    public static final List<Group> GROUPS = List.of(
            new Group("Футбол и награды", List.of(
                    "⚽", "🏆", "🥇", "🥈", "🥉", "🎖️",
                    "🧤", "🥾", "📣", "🚩", "🎺", "🪧")),
            new Group("Огонь и погода", List.of(
                    "🔥", "⭐", "💥", "⚡", "🌪️", "❄️",
                    "🌧️", "🌈", "🌙", "☀️", "🧊", "💫")),
            new Group("Звери", List.of(
                    "🦁", "🐻", "🐺", "🦊", "🦅", "🐬",
                    "🐅", "🐗", "🦈", "🐉", "🦍", "🐧",
                    "🦌", "🐂", "🦂", "🕷️", "🦇", "🐒")),
            new Group("Еда и напитки", List.of(
                    "🌯", "🍕", "☕", "🍔", "🌮", "🍟",
                    "🍗", "🍺", "🧃", "🍿", "🧅", "🌶️")),
            new Group("Азарт и точность", List.of(
                    "🍀", "🎯", "🎲", "🃏", "🎰", "🧿")),
            new Group("Характеры", List.of(
                    "😎", "🤓", "👑", "🚀", "🤠", "🥷",
                    "🤖", "👻", "🦸", "🧙", "🐸", "💀")),
            new Group("Прочее полезное", List.of(
                    "🛡️", "⚔️", "🔮", "📈", "🧠", "🎸")));

    /**
     * Тот же набор одним списком: старое приложение разделов не знает и читает только его.
     * Порядок важен — в таком виде значки и показываются при выборе.
     */
    public static final List<String> ALL = GROUPS.stream()
            .flatMap(g -> g.badges().stream())
            .toList();

    private static final Set<String> ALLOWED = Set.copyOf(ALL);

    private Badges() {
    }

    /** Приводит значок к хранимому виду: null означает «без значка». */
    public static String normalize(String badge) {
        if (badge == null) {
            return null;
        }
        String trimmed = badge.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static boolean isAllowed(String badge) {
        return badge == null || ALLOWED.contains(badge);
    }
}
