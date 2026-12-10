package com.example.predictor.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** Ключ сервера для веб-оповещений (VAPID). Одна строка с id = 1. */
@Entity
@Table(name = "web_push_keys")
public class WebPushKey {

    @Id
    private Short id;

    @Column(name = "public_key", nullable = false)
    private String publicKey;

    @Column(name = "private_key", nullable = false)
    private String privateKey;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected WebPushKey() {
    }

    public WebPushKey(String publicKey, String privateKey, Instant createdAt) {
        this.id = 1;
        this.publicKey = publicKey;
        this.privateKey = privateKey;
        this.createdAt = createdAt;
    }

    public String getPublicKey() { return publicKey; }
    public String getPrivateKey() { return privateKey; }
}
