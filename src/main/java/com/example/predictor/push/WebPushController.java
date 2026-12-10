package com.example.predictor.push;

import com.example.predictor.auth.AuthService;
import com.example.predictor.domain.AppUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Подписка браузера на оповещения веб-версии. */
@RestController
@RequestMapping("/api/webpush")
public class WebPushController {

    public record KeyDto(String publicKey) {
    }

    public record SubscribeRequest(@NotBlank @Size(max = 1000) String endpoint,
                                   @NotBlank @Size(max = 200) String p256dh,
                                   @NotBlank @Size(max = 100) String auth,
                                   @Size(max = 200) String origin) {
    }

    public record UnsubscribeRequest(@NotBlank @Size(max = 1000) String endpoint) {
    }

    private final AuthService authService;
    private final WebPushService webPush;

    public WebPushController(AuthService authService, WebPushService webPush) {
        this.authService = authService;
        this.webPush = webPush;
    }

    /** Открытый ключ сервера: без него браузер не подпишется. Секрета в нём нет. */
    @GetMapping("/key")
    public KeyDto key() {
        return new KeyDto(webPush.publicKey());
    }

    @PostMapping("/subscribe")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void subscribe(@RequestHeader(value = "Authorization", required = false) String authorization,
                          @Valid @RequestBody SubscribeRequest request) {
        AppUser user = authService.authenticate(authorization);
        webPush.subscribe(user.getId(), request.endpoint().trim(), request.p256dh().trim(),
                request.auth().trim(), request.origin());
    }

    /** Вышли на сайте или выключили оповещения: этот браузер больше не тревожим. */
    @DeleteMapping("/subscribe")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unsubscribe(@RequestHeader(value = "Authorization", required = false) String authorization,
                            @Valid @RequestBody UnsubscribeRequest request) {
        authService.authenticate(authorization);
        webPush.unsubscribe(request.endpoint().trim());
    }
}
