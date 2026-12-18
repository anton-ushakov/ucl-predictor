package com.example.predictor.round;

import com.example.predictor.common.AdminAccess;
import com.example.predictor.domain.AppUser;
import com.example.predictor.domain.FootballMatch;
import com.example.predictor.group.GroupAccess.Membership;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Насколько далеко вперёд участник видит туры.
 *
 * Туры собираются заранее, за несколько недель, и раньше участники могли загадать на матчи
 * через месяц — по таблице, которая к туру успеет перемениться. Теперь тур открывается
 * участникам за неделю до первого матча. Владелец группы и администратор приложения видят
 * всё: им состав проверять и править.
 *
 * Пока тур закрыт для участников, на него никто, кроме них двоих, не загадывает — значит,
 * его состав ещё можно пересобирать по свежей таблице.
 */
@Component
public class RoundHorizon {

    /** За сколько до первого матча тур открывается участникам. */
    public static final Duration AHEAD = Duration.ofDays(7);

    private final AdminAccess admins;

    public RoundHorizon(AdminAccess admins) {
        this.admins = admins;
    }

    /** Видит ли этот человек туры за горизонтом. */
    public boolean seesAll(AppUser user, Membership ms) {
        return ms.isOwner() || admins.isAdmin(user);
    }

    /** То же, когда под рукой роль, а не Membership. */
    public boolean seesAll(AppUser user, boolean owner) {
        return owner || admins.isAdmin(user);
    }

    /** Открыт ли тур участникам: первый его матч не дальше недели. */
    public static boolean openToMembers(List<FootballMatch> roundMatches, Instant now) {
        Instant first = firstKickoff(roundMatches);
        return first != null && first.isBefore(now.plus(AHEAD));
    }

    /** Когда тур откроется участникам; null — если матчей нет. */
    public static Instant opensAt(List<FootballMatch> roundMatches) {
        Instant first = firstKickoff(roundMatches);
        return first == null ? null : first.minus(AHEAD);
    }

    public boolean visible(AppUser user, Membership ms, List<FootballMatch> roundMatches,
                           Instant now) {
        return seesAll(user, ms) || openToMembers(roundMatches, now);
    }

    /** Для экрана тура и приёма прогнозов: за горизонтом участнику тура как будто нет. */
    public void require(AppUser user, Membership ms, List<FootballMatch> roundMatches,
                        Instant now) {
        if (!visible(user, ms, roundMatches, now)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Тур откроется за неделю до первого матча");
        }
    }

    private static Instant firstKickoff(List<FootballMatch> roundMatches) {
        Instant first = null;
        for (FootballMatch m : roundMatches) {
            if (m.getKickoffAt() != null && (first == null || m.getKickoffAt().isBefore(first))) {
                first = m.getKickoffAt();
            }
        }
        return first;
    }
}
