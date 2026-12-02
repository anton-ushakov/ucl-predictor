package com.example.predictor.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Падение приложения на телефоне участника.
 *
 * Раньше про такие случаи было известно только со слов: «приложение закрылось». Теперь
 * телефон сохраняет стектрейс у себя и отправляет его при следующем запуске — вместе с
 * версией сборки, иначе непонятно, чинить это или уже починено.
 */
@Entity
@Table(name = "app_errors")
public class AppError {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Кто прислал. Пусто — отправил незалогиненный телефон. */
    @Column(name = "user_id", updatable = false)
    private Long userId;

    @Column(name = "version_code", updatable = false)
    private Integer versionCode;

    @Column(name = "version_name", updatable = false)
    private String versionName;

    @Column(name = "android", updatable = false)
    private String android;

    @Column(name = "device", updatable = false)
    private String device;

    @Column(name = "message", nullable = false, updatable = false)
    private String message;

    @Column(name = "stack", nullable = false, updatable = false)
    private String stack;

    /** Когда упало на телефоне: отправка может прийти и через сутки. */
    @Column(name = "happened_at", nullable = false, updatable = false)
    private Instant happenedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AppError() {
    }

    public AppError(Long userId, Integer versionCode, String versionName, String android,
                    String device, String message, String stack, Instant happenedAt,
                    Instant createdAt) {
        this.userId = userId;
        this.versionCode = versionCode;
        this.versionName = versionName;
        this.android = android;
        this.device = device;
        this.message = message;
        this.stack = stack;
        this.happenedAt = happenedAt;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public Integer getVersionCode() { return versionCode; }
    public String getVersionName() { return versionName; }
    public String getMessage() { return message; }
    public String getStack() { return stack; }
    public Instant getHappenedAt() { return happenedAt; }
    public Instant getCreatedAt() { return createdAt; }
}
