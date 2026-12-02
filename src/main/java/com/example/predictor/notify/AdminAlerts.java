package com.example.predictor.notify;

import com.example.predictor.common.AdminAccess;
import com.example.predictor.common.AppTime;
import com.example.predictor.domain.AppUser;
import com.example.predictor.domain.Notification;
import com.example.predictor.domain.NotificationType;
import com.example.predictor.repository.AppUserRepository;
import com.example.predictor.repository.NotificationRepository;
import com.example.predictor.push.PushSender;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Оповещения владельцу приложения о самом приложении: данные перестали обновляться,
 * на телефоне у кого-то упало.
 *
 * Это не групповые новости, а служебные: участникам они ничего не говорят, а владельцу
 * сервера без них остаётся узнавать о поломке от друзей.
 */
@Service
public class AdminAlerts {

    private static final Logger log = LoggerFactory.getLogger(AdminAlerts.class);

    private final AdminAccess admins;
    private final AppUserRepository users;
    private final NotificationRepository notifications;
    private final PushSender push;
    private final AppTime time;

    public AdminAlerts(AdminAccess admins, AppUserRepository users,
                       NotificationRepository notifications, PushSender push, AppTime time) {
        this.admins = admins;
        this.users = users;
        this.notifications = notifications;
        this.push = push;
        this.time = time;
    }

    /**
     * Данные давно не обновлялись. Пометка — на час тишины, поэтому второе сообщение
     * придёт не раньше чем через час, а не на каждом заходе сторожа.
     */
    public void feedSilent(long hours, Instant lastOk, Instant now) {
        String key = "feed-silent:" + lastOk.truncatedTo(ChronoUnit.HOURS).getEpochSecond()
                + ":" + hours;
        send("Матчи не обновляются",
                "Последнее удачное обновление в " + time.format(lastOk) + ", это " + hours
                        + " ч назад. Сегодня матчи есть, так что дело не в тишине календаря: "
                        + "проверьте логи приложения и лимит запросов к источнику.",
                key, now);
    }

    /**
     * На телефоне упало приложение. seen — сколько таких же падений пришло за сутки:
     * одно падение бывает у всех, десять одинаковых — это уже поломка сборки.
     */
    public void appCrashed(String version, String message, long seen, Instant now) {
        String key = "app-crash:" + version + ":" + message;
        String count = seen > 1 ? " Таких за сутки: " + seen + "." : "";
        send("Приложение упало на телефоне",
                "Версия " + version + ": " + message + "." + count
                        + " Подробности — ./sql.sh --oshibki",
                key, now);
    }

    private void send(String title, String body, String key, Instant now) {
        List<Notification> fresh = new ArrayList<>();
        for (AppUser user : users.findAll()) {
            if (!admins.isAdmin(user)) {
                continue;
            }
            if (!notifications.findExisting(List.of(user.getId()), List.of(key)).isEmpty()) {
                continue;
            }
            fresh.add(new Notification(user.getId(), null, NotificationType.APP_HEALTH, key,
                    title, body, null, now));
        }
        if (fresh.isEmpty()) {
            return; // владельца приложения в базе нет либо про это уже сказали
        }
        notifications.saveAll(fresh);
        sendAfterCommit(fresh);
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
            // не доставили — оповещение всё равно видно в приложении
            log.warn("Не удалось отправить служебное оповещение: {}", e.getMessage());
        }
    }
}
