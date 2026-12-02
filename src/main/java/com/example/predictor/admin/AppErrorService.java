package com.example.predictor.admin;

import com.example.predictor.domain.AppError;
import com.example.predictor.domain.AppUser;
import com.example.predictor.notify.AdminAlerts;
import com.example.predictor.repository.AppErrorRepository;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Падения приложения на телефонах.
 *
 * Раньше об этом было известно только со слов: «у меня закрылось». Теперь приходит
 * стектрейс и версия сборки, а владелец приложения получает оповещение — но одно на
 * каждую связку «версия и ошибка», иначе одна поломка у семерых друзей обернулась бы
 * семью одинаковыми сообщениями.
 */
@Service
public class AppErrorService {

    private static final Logger log = LoggerFactory.getLogger(AppErrorService.class);

    private final AppErrorRepository errors;
    private final AdminAlerts alerts;

    public AppErrorService(AppErrorRepository errors, AdminAlerts alerts) {
        this.errors = errors;
        this.alerts = alerts;
    }

    @Transactional
    public void record(AppUser user, AppErrorController.ErrorReport report) {
        Instant now = Instant.now();
        Instant happened = parse(report.happenedAt(), now);
        String message = trim(report.message(), 500);
        errors.save(new AppError(user == null ? null : user.getId(), report.versionCode(),
                report.versionName(), report.android(), report.device(), message,
                trim(report.stack(), 20000), happened, now));
        long seen = errors.countSame(message, now.minus(Duration.ofDays(1)));
        log.warn("Приложение упало у {} (версия {}): {}",
                user == null ? "неизвестного телефона" : user.getUsername(),
                report.versionName(), message);
        alerts.appCrashed(report.versionName() == null ? "неизвестная" : report.versionName(),
                message, seen, now);
    }

    private static Instant parse(String value, Instant fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Instant.parse(value);
        } catch (RuntimeException e) {
            // время с телефона — подсказка, а не истина: не разобрали, берём своё
            return fallback;
        }
    }

    private static String trim(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
