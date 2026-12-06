package com.example.predictor.notify;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** Тексты оповещений. Чистая логика без базы, чтобы её можно было проверить тестами. */
public final class NotificationTexts {

    public record Text(String title, String body) {
    }

    private static final Locale RU = Locale.forLanguageTag("ru");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM", RU);

    private NotificationTexts() {
    }

    /** Час до закрытия приёма: присылаем только тому, кто ещё не сохранил прогноз. */
    public static Text lockSoon(String groupName, int matchesLeft) {
        return new Text(
                "Через час закрывается приём прогнозов",
                groupName + ": остался час, чтобы сохранить прогноз на "
                        + matchesLeft + " " + matchWord(matchesLeft) + ".");
    }

    /**
     * Раннее предупреждение: до закрытия приёма ещё есть время, но меньше трёх часов.
     *
     * Здесь важно и число незагаданных матчей, и время закрытия: «осталось 4 из 10,
     * закрывается в 23:00» сразу говорит, сколько работы и до каких пор.
     */
    public static Text lockEarly(String groupName, int matchesLeft, int total, String closesAt) {
        return new Text(
                "Скоро закрывается приём прогнозов",
                groupName + ": не загадано " + matchesLeft + " " + matchWord(matchesLeft)
                        + " из " + total + ", приём закрывается в " + closesAt + ".");
    }

    /**
     * Итог матча. prediction: ваш прогноз вида «2:0», null — прогноза не было.
     * points: сколько баллов принёс матч.
     */
    public static Text matchFinished(String groupName, String homeTeam, String awayTeam,
                                     int homeScore, int awayScore, String prediction, Integer points) {
        String title = homeTeam + " " + homeScore + ":" + awayScore + " " + awayTeam;
        String body = prediction == null
                ? groupName + ": вы не делали прогноз на этот матч."
                : groupName + ": ваш прогноз " + prediction + " — "
                        + points + " " + pointWord(points == null ? 0 : points) + ".";
        return new Text(title, body);
    }

    /** Итоги игрового дня: сколько набрали вы и кто идёт первым в туре. */
    public static Text daySummary(String groupName, LocalDate day, int myPoints, List<String> leaders,
                                  int leaderPoints) {
        String title = "Итоги дня, " + DAY.format(day);
        StringBuilder body = new StringBuilder(groupName + ": вы набрали за день "
                + myPoints + " " + pointWord(myPoints) + ".");
        if (!leaders.isEmpty()) {
            body.append(leaders.size() == 1 ? " Первое место в туре: " : " Делят первое место в туре: ")
                    .append(String.join(", ", leaders))
                    .append(" (").append(leaderPoints).append(" ").append(pointWord(leaderPoints)).append(").");
        }
        return new Text(title, body.toString());
    }

    /** Итоги тура: место, баллы и кто кому покупает шаурму. */
    public static Text roundSummary(String groupName, int myPlace, int myPoints,
                                    List<String> winners, List<String> losers) {
        return roundSummary(groupName, myPlace, myPoints, winners, losers, false);
    }

    /** То же; в товарищеском туре называем победителя, а про шаурму молчим. */
    public static Text roundSummary(String groupName, int myPlace, int myPoints,
                                    List<String> winners, List<String> losers, boolean friendly) {
        String title = "Итоги тура подведены";
        StringBuilder body = new StringBuilder(groupName + ": вы на " + myPlace + " месте, "
                + myPoints + " " + pointWord(myPoints) + ".");
        if (friendly) {
            body.append(friendlyWinners(winners));
        } else if (!winners.isEmpty() && !losers.isEmpty()) {
            body.append(" Шаурму покупает ").append(String.join(", ", losers))
                    .append(" и угощает ").append(String.join(", ", winners)).append(".");
        } else {
            body.append(" Все набрали поровну: победителей и проигравших нет.");
        }
        return new Text(title, body.toString());
    }

    /** Итоги тура для того, кто в нём не участвовал. */
    public static Text roundSummaryForNonParticipant(String groupName, List<String> winners,
                                                     List<String> losers) {
        return roundSummaryForNonParticipant(groupName, winners, losers, false);
    }

    /** То же с учётом товарищеского тура. */
    public static Text roundSummaryForNonParticipant(String groupName, List<String> winners,
                                                     List<String> losers, boolean friendly) {
        StringBuilder body = new StringBuilder(groupName + ": вы не делали прогнозов, поэтому в туре "
                + "не участвовали.");
        if (friendly) {
            body.append(friendlyWinners(winners));
        } else if (!winners.isEmpty() && !losers.isEmpty()) {
            body.append(" Шаурму покупает ").append(String.join(", ", losers))
                    .append(" и угощает ").append(String.join(", ", winners)).append(".");
        }
        return new Text("Итоги тура подведены", body.toString());
    }

    /** «Товарищеский тур выиграл Иньо.» — без шаурмы. */
    private static String friendlyWinners(List<String> winners) {
        if (winners.isEmpty()) {
            return " Товарищеский тур: шаурму никто не покупает.";
        }
        return (winners.size() == 1 ? " Товарищеский тур выиграл " : " Товарищеский тур выиграли ")
                + String.join(", ", winners) + ". Шаурму никто не покупает.";
    }

    static String matchWord(int count) {
        if (count % 10 == 1 && count % 100 != 11) {
            return "матч";
        }
        if (count % 10 >= 2 && count % 10 <= 4 && (count % 100 < 12 || count % 100 > 14)) {
            return "матча";
        }
        return "матчей";
    }

    static String pointWord(int count) {
        if (count % 10 == 1 && count % 100 != 11) {
            return "балл";
        }
        if (count % 10 >= 2 && count % 10 <= 4 && (count % 100 < 12 || count % 100 > 14)) {
            return "балла";
        }
        return "баллов";
    }
    /**
     * Новое сообщение в обсуждении тура. Одно оповещение на реплику: разговор тем и живёт,
     * что ответ приходит сразу, а не пачкой через полчаса.
     */
    public static Text discussion(String groupName, LocalDate week, String author, String text) {
        String title = "Обсуждение тура " + week.format(DAY);
        StringBuilder body = new StringBuilder(groupName);
        if (author != null && !author.isBlank()) {
            body.append(" · ").append(author);
        }
        if (text != null && !text.isBlank()) {
            body.append(": ").append(shorten(text, 120));
        }
        return new Text(title, body.toString());
    }

    /** Новое сообщение в чате группы. Заголовок — название группы: чат у неё один. */
    public static Text chat(String groupName, String author, String text) {
        StringBuilder body = new StringBuilder();
        if (author != null && !author.isBlank()) {
            body.append(author);
        }
        if (text != null && !text.isBlank()) {
            if (body.length() > 0) {
                body.append(": ");
            }
            body.append(shorten(text, 120));
        }
        return new Text("Чат · " + groupName, body.toString());
    }

    /** Новое голосование в группе. */
    public static Text poll(String groupName, String author, String question) {
        String who = author == null || author.isBlank() ? "Кто-то" : author;
        return new Text("Голосование · " + groupName,
                who + " спрашивает: " + shorten(question, 120));
    }

    private static String shorten(String text, int max) {
        String one = text.replace('\n', ' ').trim();
        return one.length() <= max ? one : one.substring(0, max - 1) + "…";
    }

    /** Владельцу: матчи тура не выбраны, а игры уже скоро. */
    public static Text roundSetup(String groupName, LocalDate week) {
        return new Text(
                "Матчи тура не выбраны",
                groupName + ": на неделю с " + week.format(DAY)
                        + " матчи не выбраны, а первые игры уже скоро. Без выбора тура не будет.");
    }

}
