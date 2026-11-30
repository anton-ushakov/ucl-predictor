package com.example.predictor.domain;

import jakarta.persistence.*;

import java.time.Instant;

/** Выложенная версия приложения: сам apk лежит на диске, здесь — сведения о нём. */
@Entity
@Table(name = "app_releases")
public class AppRelease {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "version_code", nullable = false)
    private int versionCode;

    @Column(name = "version_name", nullable = false, length = 40)
    private String versionName;

    @Column(name = "note", length = 400)
    private String note;

    @Column(name = "file_name", nullable = false, length = 120)
    private String fileName;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "created_by")
    private Long createdBy;

    /** Контрольная сумма файла: по ней приложение ловит недокачанный apk. */
    @Column(name = "sha256")
    private String sha256;

    /** Отпечаток сертификата подписи: по нему видно, что ключ сборки сменился. */
    @Column(name = "signer_sha256")
    private String signerSha256;

    protected AppRelease() {
    }

    public AppRelease(int versionCode, String versionName, String note, String fileName,
                      long sizeBytes, Instant createdAt, Long createdBy,
                      String sha256, String signerSha256) {
        this.versionCode = versionCode;
        this.versionName = versionName;
        this.note = note;
        this.fileName = fileName;
        this.sizeBytes = sizeBytes;
        this.createdAt = createdAt;
        this.createdBy = createdBy;
        this.sha256 = sha256;
        this.signerSha256 = signerSha256;
    }

    /** Ту же версию выложили заново: сведения обновляем, строку не плодим. */
    public void replace(String versionName, String note, String fileName, long sizeBytes,
                        Instant createdAt, Long createdBy, String sha256, String signerSha256) {
        this.versionName = versionName;
        this.note = note;
        this.fileName = fileName;
        this.sizeBytes = sizeBytes;
        this.createdAt = createdAt;
        this.createdBy = createdBy;
        this.sha256 = sha256;
        this.signerSha256 = signerSha256;
    }

    public Long getId() { return id; }
    public int getVersionCode() { return versionCode; }
    public String getVersionName() { return versionName; }
    public String getNote() { return note; }
    public String getFileName() { return fileName; }
    public long getSizeBytes() { return sizeBytes; }
    public Instant getCreatedAt() { return createdAt; }
    public Long getCreatedBy() { return createdBy; }
    public String getSha256() { return sha256; }
    public String getSignerSha256() { return signerSha256; }
}
