package com.example.predictor.domain;

import jakarta.persistence.*;

import java.time.Instant;
import java.time.LocalDate;

/**
 * Матч, который владелец группы отобрал в тур. Прогнозы делаются только на отобранные матчи,
 * и только они участвуют в подсчёте баллов.
 */
@Entity
@Table(name = "round_matches")
public class RoundMatch {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;

    /**
     * Тур, в котором лежит матч. Единственное изменяемое поле: матч переносят из тура в
     * тур вместе с прогнозами. Остальное неизменяемо — запись создаётся раз и навсегда.
     */
    @Column(name = "round_week", nullable = false)
    private LocalDate roundWeek;

    @Column(name = "match_id", nullable = false, updatable = false)
    private Long matchId;

    @Column(name = "added_by", nullable = false, updatable = false)
    private Long addedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /**
     * Матч положила подборка «Топ-матчи». Пока тур не открылся участникам и прогнозов на
     * него нет, подборка может его заменить по свежей таблице; матчи, добавленные руками,
     * не трогает никогда.
     */
    @Column(name = "auto_selected", nullable = false, updatable = false)
    private boolean autoSelected = false;

    protected RoundMatch() {
    }

    public RoundMatch(Long groupId, LocalDate roundWeek, Long matchId, Long addedBy, Instant createdAt) {
        this.groupId = groupId;
        this.roundWeek = roundWeek;
        this.matchId = matchId;
        this.addedBy = addedBy;
        this.createdAt = createdAt;
    }

    /** Матч, отобранный подборкой, а не руками. */
    public static RoundMatch auto(Long groupId, LocalDate roundWeek, Long matchId, Long addedBy,
                                  Instant createdAt) {
        RoundMatch rm = new RoundMatch(groupId, roundWeek, matchId, addedBy, createdAt);
        rm.autoSelected = true;
        return rm;
    }

    public boolean isAutoSelected() {
        return autoSelected;
    }

    /**
     * Матч аннулирован: в составе тура он остаётся и прогнозы на него тоже, а в баллах
     * не участвует. Изменяемое поле — как и тур: обе отметки ставят уже после создания.
     */
    @Column(name = "cancelled", nullable = false)
    private boolean cancelled = false;

    public void setCancelled(boolean cancelled) {
        this.cancelled = cancelled;
    }

    public boolean isCancelled() {
        return cancelled;
    }

    /** Перенести матч в другой тур: прогнозы привязаны к матчу и остаются на месте. */
    public void moveTo(LocalDate roundWeek) {
        this.roundWeek = roundWeek;
    }

    public Long getId() { return id; }
    public Long getGroupId() { return groupId; }
    public LocalDate getRoundWeek() { return roundWeek; }
    public Long getMatchId() { return matchId; }
    public Long getAddedBy() { return addedBy; }
    public Instant getCreatedAt() { return createdAt; }
}
