package com.example.predictor.domain;

import com.example.predictor.scoring.Scoring;
import jakarta.persistence.*;

import java.time.Instant;
import java.util.List;

@Entity
@Table(name = "friend_groups")
public class FriendGroup {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "invite_code", nullable = false, unique = true, length = 16)
    private String inviteCode;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    /** За сколько минут до начала матча закрывается приём прогнозов (0: в момент начала). */
    @Column(name = "lock_minutes_before", nullable = false)
    private int lockMinutesBefore = 0;

    /** Дополнительные показатели через запятую, по порядку применения. Пусто: без них. */
    @Column(nullable = false, length = 200)
    private String tiebreakers = Tiebreaker.EXACT_SCORES.name();

    @Enumerated(EnumType.STRING)
    @Column(name = "reveal_mode", nullable = false, length = 20)
    private RevealMode revealMode = RevealMode.AFTER_OWN_SUBMIT;

    /** Прибавлять ли к счёту голы добавочного времени. */
    @Column(name = "count_extra_time", nullable = false)
    private boolean countExtraTime = false;

    /** Прибавлять ли к счёту голы серии пенальти. */
    @Column(name = "count_penalties", nullable = false)
    private boolean countPenalties = false;

    protected FriendGroup() {
    }

    public FriendGroup(String name, String inviteCode) {
        this.name = name;
        this.inviteCode = inviteCode;
    }

    @Enumerated(EnumType.STRING)
    @Column(name = "submission_mode", nullable = false, length = 20)
    private SubmissionMode submissionMode = SubmissionMode.WHOLE_ROUND;

    @Column(name = "exact_score_points", nullable = false)
    private int exactScorePoints = Scoring.DEFAULT.exactScorePoints();

    @Column(name = "goal_diff_points", nullable = false)
    private int goalDiffPoints = Scoring.DEFAULT.goalDiffPoints();

    @Column(name = "outcome_points", nullable = false)
    private int outcomePoints = Scoring.DEFAULT.outcomePoints();

    /** Показывать русские названия команд, если они есть в словаре. */
    @Column(name = "use_russian_names", nullable = false)
    private boolean useRussianNames = true;

    /** Кто может собирать состав тура. */
    @Enumerated(EnumType.STRING)
    @Column(name = "match_selection", nullable = false, length = 10)
    private MatchSelection matchSelection = MatchSelection.OWNER;

    /** Разрешён ли джокер: один матч тура с удвоенными баллами. */
    @Column(name = "joker_enabled", nullable = false)
    private boolean jokerEnabled = false;

    /**
     * Подборка «Топ-матчи»: из каждого большого чемпионата три пары с наименьшей суммой
     * мест в своей таблице. Туры собираются сами, по номерам туров чемпионатов.
     */
    @Column(name = "top_matches", nullable = false)
    private boolean topMatches = false;

    /**
     * Сколько матчей должно быть в туре подборки. Если из трёх лучших пар каждого
     * чемпионата столько не набралось, добираются следующие по силе. Когда матчей в
     * природе меньше — тур собирается из того, что есть, и об этом говорится вслух.
     */
    @Column(name = "top_matches_min", nullable = false)
    private int topMatchesMin = 8;

    public void changeSettings(int lockMinutesBefore, List<Tiebreaker> tiebreakerList, RevealMode revealMode,
                               ScoreBasis scoreBasis, SubmissionMode submissionMode, Scoring scoring,
                               boolean useRussianNames, boolean jokerEnabled,
                               MatchSelection matchSelection, boolean topMatches,
                               int topMatchesMin) {
        this.topMatches = topMatches;
        this.topMatchesMin = topMatchesMin;
        this.matchSelection = matchSelection;
        this.useRussianNames = useRussianNames;
        this.jokerEnabled = jokerEnabled;
        this.submissionMode = submissionMode;
        this.exactScorePoints = scoring.exactScorePoints();
        this.goalDiffPoints = scoring.goalDiffPoints();
        this.outcomePoints = scoring.outcomePoints();
        this.lockMinutesBefore = lockMinutesBefore;
        this.tiebreakers = Tiebreaker.toCsv(tiebreakerList);
        this.revealMode = revealMode;
        this.countExtraTime = scoreBasis.extraTime();
        this.countPenalties = scoreBasis.penalties();
    }

    public Scoring scoring() {
        return new Scoring(exactScorePoints, goalDiffPoints, outcomePoints);
    }

    public SubmissionMode getSubmissionMode() {
        return submissionMode;
    }

    public ScoreBasis scoreBasis() {
        return new ScoreBasis(countExtraTime, countPenalties);
    }

    /** Переименование группы владельцем. */
    public void rename(String newName) {
        this.name = newName;
    }

    public void changeInviteCode(String newCode) {
        this.inviteCode = newCode;
    }

    public List<Tiebreaker> tiebreakerList() {
        return Tiebreaker.parseList(tiebreakers);
    }

    public Long getId() { return id; }
    public String getName() { return name; }
    public String getInviteCode() { return inviteCode; }
    public Instant getCreatedAt() { return createdAt; }
    public int getLockMinutesBefore() { return lockMinutesBefore; }
    public String getTiebreakers() { return tiebreakers; }
    public RevealMode getRevealMode() { return revealMode; }
    public boolean isUseRussianNames() { return useRussianNames; }
    public boolean isJokerEnabled() { return jokerEnabled; }
    public int getTopMatchesMin() { return topMatchesMin; }

    public boolean isTopMatches() { return topMatches; }
    public MatchSelection getMatchSelection() { return matchSelection; }
}
