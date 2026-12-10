package com.example.predictor.push;

import com.example.predictor.domain.Notification;
import com.example.predictor.domain.NotificationType;
import com.example.predictor.domain.WebPushKey;
import com.example.predictor.domain.WebPushSubscription;
import com.example.predictor.repository.WebPushKeyRepository;
import com.example.predictor.repository.WebPushSubscriptionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Оповещения веб-версии: Safari на iPhone (сайт, добавленный на главный экран) и браузеры
 * на Android и компьютере. Те же оповещения, что уходят в приложение, — просто другим путём:
 * через сервис доставки Apple или Google, по адресу, который выдал браузер.
 *
 * Как и в PushSender, всё здесь необязательное: не дошло — участник увидит оповещение в
 * приложении или на сайте. Ошибки только в лог.
 */
@Service
public class WebPushService {

    private static final Logger log = LoggerFactory.getLogger(WebPushService.class);
    /** Сколько сервис доставки хранит оповещение, если телефон вне сети. */
    private static final int TTL_SECONDS = 24 * 3600;

    private final WebPushKeyRepository keys;
    private final WebPushSubscriptionRepository subscriptions;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    private volatile WebPushKey cached;

    public WebPushService(WebPushKeyRepository keys, WebPushSubscriptionRepository subscriptions) {
        this.keys = keys;
        this.subscriptions = subscriptions;
    }

    /** Открытый ключ сервера: браузер подписывается именно на него. Создаётся при первом спросе. */
    public synchronized String publicKey() {
        return key().getPublicKey();
    }

    private synchronized WebPushKey key() {
        if (cached != null) {
            return cached;
        }
        WebPushKey stored = keys.findById((short) 1).orElse(null);
        if (stored == null) {
            try {
                WebPushCrypto.Keys fresh = WebPushCrypto.generate();
                stored = keys.save(new WebPushKey(fresh.publicKey(), fresh.privateKey(), Instant.now()));
                log.info("Создан ключ сервера для веб-оповещений");
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("Не удалось создать ключ для веб-оповещений", e);
            }
        }
        cached = stored;
        return stored;
    }

    public void subscribe(Long userId, String endpoint, String p256dh, String auth, String origin) {
        Instant now = Instant.now();
        String site = origin != null && origin.startsWith("https://") ? origin : null;
        WebPushSubscription existing = subscriptions.findByEndpoint(endpoint).orElse(null);
        if (existing == null) {
            subscriptions.save(new WebPushSubscription(userId, endpoint, p256dh, auth, site, now));
        } else {
            existing.update(userId, p256dh, auth, site, now);
            subscriptions.save(existing);
        }
    }

    public void unsubscribe(String endpoint) {
        subscriptions.deleteByEndpoint(endpoint);
    }

    /** Разослать пачку оповещений тем, кто подписан в браузере. */
    public void push(List<Notification> list) {
        if (list == null || list.isEmpty()) {
            return;
        }
        Set<Long> userIds = new HashSet<>();
        for (Notification n : list) {
            userIds.add(n.getUserId());
        }
        Map<Long, List<WebPushSubscription>> byUser = new HashMap<>();
        for (WebPushSubscription s : subscriptions.findByUserIdIn(userIds)) {
            byUser.computeIfAbsent(s.getUserId(), k -> new ArrayList<>()).add(s);
        }
        if (byUser.isEmpty()) {
            return;
        }
        PrivateKey signing;
        String publicKey;
        try {
            WebPushKey k = key();
            signing = WebPushCrypto.privateKey(k.getPrivateKey());
            publicKey = k.getPublicKey();
        } catch (GeneralSecurityException | RuntimeException e) {
            log.warn("Веб-оповещения: ключ сервера недоступен: {}", e.getMessage());
            return;
        }
        int sent = 0;
        for (Notification n : list) {
            // новая версия приложения сайту ни к чему: он обновляется сам
            if (n.getType() == NotificationType.APP_UPDATE) {
                continue;
            }
            byte[] payload = payload(n);
            for (WebPushSubscription s : byUser.getOrDefault(n.getUserId(), List.of())) {
                if (send(s, payload, signing, publicKey)) {
                    sent++;
                }
            }
        }
        if (sent > 0) {
            log.info("Веб-оповещений отправлено: {}", sent);
        }
    }

    private boolean send(WebPushSubscription s, byte[] payload, PrivateKey signing, String publicKey) {
        try {
            URI endpoint = URI.create(s.getEndpoint());
            String audience = endpoint.getScheme() + "://" + endpoint.getHost()
                    + (endpoint.getPort() > 0 ? ":" + endpoint.getPort() : "");
            String subject = s.getOrigin() != null ? s.getOrigin() : "mailto:shaurma-league@users.noreply.invalid";
            String jwt = WebPushCrypto.vapidToken(audience, subject, signing,
                    Instant.now().plus(Duration.ofHours(12)).getEpochSecond());
            byte[] body = WebPushCrypto.encrypt(payload, s.getP256dh(), s.getAuth());
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "vapid t=" + jwt + ", k=" + publicKey)
                    .header("Content-Encoding", "aes128gcm")
                    .header("Content-Type", "application/octet-stream")
                    .header("TTL", String.valueOf(TTL_SECONDS))
                    .header("Urgency", "high")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status == 404 || status == 410) {
                // браузер отписался или подписка устарела: больше сюда не шлём
                subscriptions.deleteByEndpoint(s.getEndpoint());
                return false;
            }
            if (status >= 300) {
                log.warn("Веб-оповещение не принято ({}): {}", status, truncate(response.body()));
                return false;
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            log.warn("Веб-оповещение не отправлено: {}", e.getMessage());
            return false;
        }
    }

    /** Что показать и куда вести по нажатию: адреса экранов веб-версии. */
    static byte[] payload(Notification n) {
        String url;
        if (n.getType() == NotificationType.CHAT) {
            url = "/#/chat";
        } else if (n.getType() == NotificationType.POLL) {
            url = "/#/polls";
        } else if (n.getRoundWeek() != null) {
            url = "/#/round/" + n.getRoundWeek();
        } else {
            url = "/#/";
        }
        String json = "{\"title\":\"" + escape(n.getTitle()) + "\",\"body\":\"" + escape(n.getBody())
                + "\",\"url\":\"" + url + "\",\"tag\":\"n" + n.getId() + "\"}";
        return json.getBytes(StandardCharsets.UTF_8);
    }

    private static String escape(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    private static String truncate(String s) {
        return s == null ? "" : s.length() > 200 ? s.substring(0, 200) : s;
    }
}
