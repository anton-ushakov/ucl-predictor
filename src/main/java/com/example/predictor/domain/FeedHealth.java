package com.example.predictor.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Когда обновление данных последний раз прошло успешно.
 *
 * Нужно сторожу: тихо остановившееся обновление снаружи не отличить от работающего —
 * приложение открывается, счёт показывается, просто он вчерашний.
 */
@Entity
@Table(name = "feed_health")
public class FeedHealth {

    @Id
    @Column(name = "name", nullable = false, updatable = false)
    private String name;

    @Column(name = "last_ok_at", nullable = false)
    private Instant lastOkAt;

    protected FeedHealth() {
    }

    public FeedHealth(String name, Instant lastOkAt) {
        this.name = name;
        this.lastOkAt = lastOkAt;
    }

    public String getName() { return name; }
    public Instant getLastOkAt() { return lastOkAt; }

    public void seen(Instant when) {
        this.lastOkAt = when;
    }
}
