package com.example.predictor.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Подписка браузера на оповещения: куда слать (endpoint у Apple или Google) и чем
 * шифровать (ключи браузера). Выдаёт её сам браузер, веб-версия передаёт сюда.
 */
@Entity
@Table(name = "web_push_subscriptions")
public class WebPushSubscription {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, unique = true)
    private String endpoint;

    @Column(nullable = false)
    private String p256dh;

    @Column(nullable = false)
    private String auth;

    private String origin;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "seen_at", nullable = false)
    private Instant seenAt;

    protected WebPushSubscription() {
    }

    public WebPushSubscription(Long userId, String endpoint, String p256dh, String auth,
                               String origin, Instant now) {
        this.userId = userId;
        this.endpoint = endpoint;
        this.createdAt = now;
        update(userId, p256dh, auth, origin, now);
    }

    /** Браузер подписался заново (или на нём вошёл другой участник). */
    public void update(Long userId, String p256dh, String auth, String origin, Instant now) {
        this.userId = userId;
        this.p256dh = p256dh;
        this.auth = auth;
        if (origin != null) {
            this.origin = origin;
        }
        this.seenAt = now;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getEndpoint() { return endpoint; }
    public String getP256dh() { return p256dh; }
    public String getAuth() { return auth; }
    public String getOrigin() { return origin; }
}
