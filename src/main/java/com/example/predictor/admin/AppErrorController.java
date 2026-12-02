package com.example.predictor.admin;

import com.example.predictor.auth.AuthService;
import com.example.predictor.domain.AppUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Отчёт о падении приложения.
 *
 * Телефон сохраняет падение у себя и отправляет при следующем запуске: в момент падения
 * отправлять нечем — приложение как раз и закрывается.
 */
@RestController
@RequestMapping("/api/app/errors")
public class AppErrorController {

    /**
     * stack обрезается на телефоне, но и здесь есть предел: отчёт должен помочь понять
     * причину, а не стать способом залить в базу мегабайт текста.
     */
    public record ErrorReport(@NotBlank @Size(max = 500) String message,
                              @NotBlank @Size(max = 20000) String stack,
                              Integer versionCode,
                              @Size(max = 50) String versionName,
                              @Size(max = 50) String android,
                              @Size(max = 100) String device,
                              String happenedAt) {
    }

    private final AuthService auth;
    private final AppErrorService errors;

    public AppErrorController(AuthService auth, AppErrorService errors) {
        this.auth = auth;
        this.errors = errors;
    }

    /**
     * Отправить отчёт. Вход не обязателен: упасть приложение может и до входа, а знать о
     * таком падении нужно тем более.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void report(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody ErrorReport report) {
        AppUser user = auth.authenticateOrNull(authorization);
        errors.record(user, report);
    }
}
