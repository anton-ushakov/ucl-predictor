package com.example.predictor.auth;

import com.example.predictor.common.AuthModeConfig;
import com.example.predictor.domain.AppUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api")
public class AuthController {

    /** Имя участника: русские и латинские буквы, цифры и знаки _ . - */
    static final String USERNAME_PATTERN = "[\\p{IsCyrillic}A-Za-z0-9_.-]+";
    static final String USERNAME_MESSAGE = "Имя: русские или латинские буквы, цифры и знаки _ . -";

    public record RegisterRequest(
            @NotBlank
            @Size(min = 3, max = 30)
            @Pattern(regexp = USERNAME_PATTERN, message = USERNAME_MESSAGE)
            String username,

            @NotBlank
            @Size(min = 6, max = 72)
            String password) {
    }

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {
    }

    /** admin=true: владелец приложения, он может рассылать объявления всем участникам. */
    public record MeResponse(Long id, String username, boolean mustChangePassword,
                             boolean mustSetPin, boolean admin, String badge) {
    }

    /** Значок перед именем. Пустое значение убирает его. */
    public record BadgeRequest(@Size(max = 16) String badge) {
    }

    /**
     * badges — тот же набор одним списком: старое приложение разделов не знает.
     * groups — он же, разложенный по смыслу, для нового экрана выбора.
     */
    public record BadgesResponse(List<String> badges, String mine, List<Badges.Group> groups) {

        public BadgesResponse(List<String> badges, String mine) {
            this(badges, mine, Badges.GROUPS);
        }
    }

    public record ChangePasswordRequest(@NotBlank String currentPassword,
                                        @NotBlank @Size(min = 6, max = 72) String newPassword) {
    }

    public record RecoverRequest(@NotBlank String username,
                                 @NotBlank String recoveryCode,
                                 @NotBlank @Size(min = 6, max = 72) String newPassword) {
    }

    public record NewRecoveryCodeRequest(@NotBlank String password) {
    }

    /** Регистрация и вход в простом режиме: логин и PIN-код. */
    public record SimpleAuthRequest(
            @NotBlank @Size(min = 3, max = 30)
            @Pattern(regexp = USERNAME_PATTERN, message = USERNAME_MESSAGE)
            String username,
            String pin) {
    }

    public record SetPinRequest(@NotBlank String pin) {
    }

    /** Что умеет этот сервер: приложение подстраивает экраны под режим входа. */
    public record ServerConfigDto(String authMode, boolean passwordsEnabled, boolean requestsEnabled,
                                  String description) {
    }

    private final AuthService auth;
    private final AuthModeConfig authMode;
    private final com.example.predictor.common.AdminAccess adminAccess;

    public AuthController(AuthService auth, AuthModeConfig authMode,
                          com.example.predictor.common.AdminAccess adminAccess) {
        this.authMode = authMode;
        this.auth = auth;
        this.adminAccess = adminAccess;
    }

    @PostMapping("/auth/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResponse register(@Valid @RequestBody RegisterRequest request) {
        return signup(auth.register(request.username(), request.password()));
    }

    @PostMapping("/auth/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return auth.login(request.username(), request.password());
    }

    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        auth.logout(authorization);
    }

    /** Открыто без входа: приложению нужно знать режим до того, как показать экран входа. */
    @GetMapping("/config")
    public ServerConfigDto config() {
        return new ServerConfigDto(authMode.mode().name(), authMode.passwordsEnabled(),
                authMode.requestsEnabled(),
                authMode.passwordsEnabled()
                        ? "Вход по логину и паролю, вступление в группу по коду приглашения"
                        : "Вход по логину, вступление в группу по приглашению или заявке");
    }

    /** Простой режим: первый вход, придумываем имя. */
    @PostMapping("/auth/simple/register")
    public AuthResponse registerSimple(@Valid @RequestBody SimpleAuthRequest request) {
        return signup(auth.registerSimple(request.username(), request.pin()));
    }

    /** Простой режим: вход на новом телефоне по тому же имени. */
    @PostMapping("/auth/simple/login")
    public AuthResponse loginSimple(@Valid @RequestBody SimpleAuthRequest request) {
        return auth.loginSimple(request.username(), request.pin());
    }

    /** Задать или сменить PIN-код. */
    @PostMapping("/auth/simple/pin")
    public AuthResponse setPin(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody SetPinRequest request) {
        AppUser user = auth.authenticate(authorization);
        return auth.setPin(user, request.pin());
    }

    @GetMapping("/me")
    public MeResponse me(@RequestHeader(value = "Authorization", required = false) String authorization) {
        AppUser user = auth.authenticate(authorization);
        return new MeResponse(user.getId(), user.getUsername(), user.isMustChangePassword(),
                user.isMustSetPin(), adminAccess.isAdmin(user), user.getBadge());
    }

    /** Набор значков, из которых можно выбрать, и текущий выбор участника. */
    @GetMapping("/badges")
    public BadgesResponse badges(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        AppUser user = auth.authenticate(authorization);
        return new BadgesResponse(Badges.ALL, user.getBadge());
    }

    @PutMapping("/auth/badge")
    public BadgesResponse setBadge(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody BadgeRequest request) {
        AppUser user = auth.authenticate(authorization);
        String saved = auth.setBadge(user, request.badge());
        return new BadgesResponse(Badges.ALL, saved);
    }

    /** Сменить своё имя. Дальше вход по новому имени: прогнозы и итоги остаются на месте. */
    @PutMapping("/auth/username")
    public AuthService.MeResponseName rename(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody RenameRequest request) {
        AppUser user = auth.authenticate(authorization);
        return auth.renameSelf(user, request.username());
    }

    public record RenameRequest(@NotBlank @Size(min = 2, max = 40) String username) {
    }

    /** Смена пароля тем, кто помнит текущий. В ответе новый токен: старые входы отзываются. */
    @PostMapping("/auth/password")
    public AuthResponse changePassword(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody ChangePasswordRequest request) {
        AppUser user = auth.authenticate(authorization);
        return auth.changePassword(user, request.currentPassword(), request.newPassword());
    }

    /** Новый пароль по коду восстановления: вход не нужен. В ответе токен и новый код восстановления. */
    @PostMapping("/auth/recover")
    public AuthResponse recover(@Valid @RequestBody RecoverRequest request) {
        return auth.recover(request.username(), request.recoveryCode(), request.newPassword());
    }

    /** Новый код восстановления вместо потерянного. Нужен текущий пароль. */
    @PostMapping("/auth/recovery-code")
    public AuthResponse newRecoveryCode(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody NewRecoveryCodeRequest request) {
        AppUser user = auth.authenticate(authorization);
        return auth.newRecoveryCode(user, request.password());
    }

    /**
     * Заявку отдаём отказом с объяснением: учётная запись уже создана и ждёт одобрения,
     * а впускать по ней пока нельзя.
     */
    private static AuthResponse signup(AuthService.SignupResult result) {
        if (result.pending() != null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN, result.pending());
        }
        return result.token();
    }
}
