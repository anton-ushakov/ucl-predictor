package com.example.predictor.feed;

import com.example.predictor.common.AppTime;
import com.example.predictor.domain.FeedHealth;
import com.example.predictor.notify.AdminAlerts;
import com.example.predictor.repository.FeedHealthRepository;
import com.example.predictor.repository.MatchRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Сторож свежести данных.
 *
 * Сервер живёт на домашнем ноутбуке, и худшая его поломка — не падение, а тишина: матчи
 * перестали обновляться, а снаружи всё как обычно, просто счёт вчерашний. Так бывает,
 * когда кончился лимит запросов к источнику, сменился токен или задача споткнулась на
 * ошибке, которую проглотил catch.
 *
 * Поэтому каждое удачное обновление отмечается здесь, а сторож сравнивает отметку с
 * текущим временем — и, если матчи на сегодня есть, а обновления давно не было, говорит
 * об этом владельцу приложения. В дни без матчей молчит: тишина там нормальна.
 */
@Service
public class FeedWatchdog {

    private static final Logger log = LoggerFactory.getLogger(FeedWatchdog.class);

    /** Сколько можно молчать, пока это не странно. Обновление ходит раз в полчаса. */
    private static final Duration SILENCE = Duration.ofHours(2);

    /** Имя отметки: источников несколько, но для сторожа важно, что прошёл хоть один. */
    public static final String MATCHES = "matches";

    private final FeedHealthRepository health;
    private final MatchRepository matches;
    private final AdminAlerts alerts;
    private final AppTime time;

    public FeedWatchdog(FeedHealthRepository health, MatchRepository matches, AdminAlerts alerts,
                        AppTime time) {
        this.health = health;
        this.matches = matches;
        this.alerts = alerts;
        this.time = time;
    }

    /** Обновление прошло: запоминаем время. */
    @Transactional
    public void ok(String name, Instant when) {
        FeedHealth row = health.findById(name).orElse(null);
        if (row == null) {
            health.save(new FeedHealth(name, when));
            return;
        }
        row.seen(when);
        health.save(row);
    }

    /**
     * Давно ли обновлялись данные. Молчит, если на сегодня матчей нет вовсе: в такие дни
     * источнику нечего отдавать, и отсутствие обновлений ничего не значит.
     */
    @Transactional
    public void check(Instant now) {
        LocalDate today = LocalDate.ofInstant(now, time.zone());
        Instant dayStart = today.atStartOfDay(time.zone()).toInstant();
        Instant dayEnd = dayStart.plus(Duration.ofDays(1));
        if (matches.countByKickoffAtBetween(dayStart, dayEnd) == 0) {
            return;
        }
        FeedHealth row = health.findById(MATCHES).orElse(null);
        if (row == null) {
            // ни одного удачного обновления с тех пор, как сторож появился
            return;
        }
        Duration silent = Duration.between(row.getLastOkAt(), now);
        if (silent.compareTo(SILENCE) < 0) {
            return;
        }
        long hours = Math.max(1, silent.toHours());
        log.warn("Матчи не обновлялись {} ч: последнее удачное обновление {}", hours,
                row.getLastOkAt());
        alerts.feedSilent(hours, row.getLastOkAt(), now);
    }
}
