package com.example.predictor.notify;

import com.example.predictor.domain.FriendGroup;
import com.example.predictor.domain.GroupMember;
import com.example.predictor.domain.Notification;
import com.example.predictor.domain.NotificationType;
import com.example.predictor.repository.GroupMemberRepository;
import com.example.predictor.repository.NotificationRepository;
import com.example.predictor.push.PushSender;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * «В туре подборки матчей меньше, чем просили».
 *
 * Без этого тур из пяти матчей выглядит поломкой: в настройках стоит восемь, а пришло
 * пять. Поднимать минимум в таком случае бесполезно — больше в этом туре чемпионатов
 * просто не играют, и сказать об этом честнее, чем оставить человека в догадках.
 */
@Service
public class TopMatchesAlerts {

    private static final Logger log = LoggerFactory.getLogger(TopMatchesAlerts.class);

    private final GroupMemberRepository members;
    private final NotificationRepository notifications;
    private final PushSender push;

    public TopMatchesAlerts(GroupMemberRepository members, NotificationRepository notifications,
                            PushSender push) {
        this.members = members;
        this.notifications = notifications;
        this.push = push;
    }

    /**
     * available — сколько матчей есть на самом деле, wanted — сколько просили в настройках.
     * Ключ оповещения включает оба числа: пока они те же, второй раз никого не трогаем, а
     * если матчей прибавилось или минимум подняли — скажем заново.
     */
    public void tooFew(FriendGroup group, LocalDate roundKey, int available, int wanted,
                       Instant now) {
        String key = "top-few:" + group.getId() + ":" + roundKey + ":" + available + ":" + wanted;
        // Это разговор про настройку, а менять её может только владелец группы. Остальным
        // сообщение ничего не давало: их звали поправить то, чего они не видят.
        List<Long> ids = new ArrayList<>();
        for (GroupMember gm : members.findAllWithUser(group.getId())) {
            if (gm.getRole() == com.example.predictor.domain.GroupRole.OWNER
                    && !gm.getUser().isBlocked()) {
                ids.add(gm.getUser().getId());
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        Set<Long> already = new HashSet<>();
        for (Notification n : notifications.findExisting(ids, List.of(key))) {
            already.add(n.getUserId());
        }

        String body = "В туре «Топ-матчи» будет " + available + " " + matchWord(available)
                + ", а в настройках группы стоит " + wanted + ". Больше в этом туре "
                + "чемпионаты не играют, поэтому число не изменится, какой минимум ни "
                + "поставить.";
        List<Notification> fresh = new ArrayList<>();
        for (Long id : ids) {
            if (!already.contains(id)) {
                fresh.add(new Notification(id, group.getId(), NotificationType.SUMMARY, key,
                        "Матчей в подборке меньше обычного", body, roundKey, now));
            }
        }
        if (fresh.isEmpty()) {
            return;
        }
        notifications.saveAll(fresh);
        sendAfterCommit(fresh);
    }

    /**
     * «Тур уже идёт — новый матч в него не добавлен».
     *
     * Подборка пересобирается каждые полчаса, и источник иногда отдаёт матч, которого
     * раньше не было. Дописать его в тур, где уже сыгран первый матч, нельзя: у одних
     * прогноз на него есть, у других его не было и быть не могло. Поэтому матч остаётся
     * в стороне, а владелец решает сам — добавить руками или оставить как есть.
     */
    public void notAdded(FriendGroup group, LocalDate roundKey, Long matchId, String title,
                         Instant now) {
        String key = "top-late:" + group.getId() + ":" + roundKey + ":" + matchId;
        List<Long> ids = new ArrayList<>();
        for (GroupMember gm : members.findAllWithUser(group.getId())) {
            if (gm.getRole() == com.example.predictor.domain.GroupRole.OWNER
                    && !gm.getUser().isBlocked()) {
                ids.add(gm.getUser().getId());
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        Set<Long> already = new HashSet<>();
        for (Notification n : notifications.findExisting(ids, List.of(key))) {
            already.add(n.getUserId());
        }
        String body = "В подборку просился матч " + title + ", но тур уже идёт, и состав в нём "
                + "больше не меняется. Если матч нужен, добавьте его руками в «Состав тура» — "
                + "но учтите, что те, кто уже сдал прогноз, загадать его не смогут.";
        List<Notification> fresh = new ArrayList<>();
        for (Long id : ids) {
            if (!already.contains(id)) {
                fresh.add(new Notification(id, group.getId(), NotificationType.SUMMARY, key,
                        "Матч не добавлен в идущий тур", body, roundKey, now));
            }
        }
        if (fresh.isEmpty()) {
            return;
        }
        notifications.saveAll(fresh);
        sendAfterCommit(fresh);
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

    private void sendAfterCommit(List<Notification> fresh) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            safePush(fresh);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                safePush(fresh);
            }
        });
    }

    private void safePush(List<Notification> fresh) {
        try {
            push.push(fresh);
        } catch (RuntimeException e) {
            // не доставили — тур всё равно собран, в приложении он виден
            log.warn("Не удалось сказать про короткую подборку: {}", e.getMessage());
        }
    }
}
