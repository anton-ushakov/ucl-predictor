package com.example.predictor.round;

import com.example.predictor.auth.AuthService;
import com.example.predictor.domain.AppUser;
import com.example.predictor.round.HistoryService.HistoryRound;
import com.example.predictor.round.HistoryService.LeaderRow;
import com.example.predictor.round.RoundDtos.ProposeRequest;
import com.example.predictor.round.RoundDtos.RoundSummary;
import com.example.predictor.round.RoundDtos.ScoreDecisionView;
import com.example.predictor.round.RoundDtos.VoteRequest;
import com.example.predictor.round.RoundDtos.RoundView;
import com.example.predictor.round.RoundDtos.SubmitRequest;
import com.example.predictor.round.RoundDtos.SubmitResult;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/groups/{groupId}")
public class RoundController {

    private final AuthService auth;
    private final RoundService rounds;
    private final HistoryService history;
    private final ScoreDecisionService decisions;
    private final SeasonService seasons;
    private final SeasonReportService reports;
    private final RoundRecountService recounts;
    private final ExhibitionService exhibitions;

    public RoundController(AuthService auth, RoundService rounds, HistoryService history,
                           ScoreDecisionService decisions, SeasonService seasons,
                           SeasonReportService reports, RoundRecountService recounts,
                           ExhibitionService exhibitions) {
        this.exhibitions = exhibitions;
        this.recounts = recounts;
        this.reports = reports;
        this.seasons = seasons;
        this.decisions = decisions;
        this.auth = auth;
        this.rounds = rounds;
        this.history = history;
    }

    /** Туры (недели) с матчами: текущая, следующая и недавние прошлые. */
    @GetMapping("/rounds")
    public List<RoundSummary> rounds(@RequestHeader(value = "Authorization", required = false) String authorization,
                                     @PathVariable("groupId") Long groupId) {
        AppUser user = auth.authenticate(authorization);
        return rounds.rounds(user, groupId);
    }

    /** Экран тура: матчи, мои прогнозы, чужие прогнозы (по правилам показа), таблица тура. */
    @GetMapping("/rounds/{week}")
    public RoundView round(@RequestHeader(value = "Authorization", required = false) String authorization,
                           @PathVariable("groupId") Long groupId,
                           @PathVariable("week") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate week) {
        AppUser user = auth.authenticate(authorization);
        return rounds.view(user, groupId, week);
    }

    public record RecountResult(String message) {
    }

    public record ExhibitionRequest(@jakarta.validation.constraints.NotNull Boolean out) {
    }

    /**
     * Играть этот тур вне конкурса: баллы идут в зачёт сезона, а шаурму участник не покупает
     * и не получает. Решает каждый за себя и только пока итоги не подведены.
     */
    @PutMapping("/rounds/{week}/exhibition")
    public ExhibitionService.Answer exhibition(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("week") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate week,
            @Valid @RequestBody ExhibitionRequest request) {
        AppUser user = auth.authenticate(authorization);
        return exhibitions.set(user, groupId, week, Boolean.TRUE.equals(request.out()));
    }

    /**
     * Пересчитать итоги тура по текущему счёту матчей. Нужно, когда источник поправил счёт
     * задним числом: правила тура остаются прежними, меняются только баллы.
     */
    @PostMapping("/rounds/{week}/recount")
    public RecountResult recount(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("week") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate week) {
        AppUser user = auth.authenticate(authorization);
        return new RecountResult(recounts.recountByHand(user, groupId, week));
    }

    /** Сохранить прогнозы на все открытые матчи тура. Изменить их после этого нельзя. */
    @PostMapping("/rounds/{week}/predictions")
    @ResponseStatus(HttpStatus.CREATED)
    public SubmitResult submit(@RequestHeader(value = "Authorization", required = false) String authorization,
                               @PathVariable("groupId") Long groupId,
                               @PathVariable("week") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate week,
                               @Valid @RequestBody SubmitRequest request) {
        AppUser user = auth.authenticate(authorization);
        return rounds.submit(user, groupId, week, request);
    }

    /** Что осталось загадать за подопечного участника. */
    @GetMapping("/rounds/{week}/predictions/for/{userId}")
    public RoundDtos.ProxyRound proxyRound(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("week") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate week,
            @PathVariable("userId") Long userId) {
        AppUser user = auth.authenticate(authorization);
        return rounds.proxyRound(user, groupId, week, userId);
    }

    /**
     * Сохранить прогноз за подопечного участника. Правила те же, что и для своего; рядом с
     * прогнозом сохраняется, кто его внёс, и это видно всем в туре.
     */
    @PostMapping("/rounds/{week}/predictions/for/{userId}")
    @ResponseStatus(HttpStatus.CREATED)
    public SubmitResult submitFor(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("week") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate week,
            @PathVariable("userId") Long userId,
            @Valid @RequestBody SubmitRequest request) {
        AppUser user = auth.authenticate(authorization);
        return rounds.submitFor(user, groupId, week, userId, request);
    }

    /**
     * Владелец решает, что делать с матчем, по которому нет данных о добавочном времени или пенальти:
     * предложить счёт по основному времени (true, нужно согласие остальных участников тура)
     * или не учитывать матч (false).
     */
    @PostMapping("/matches/{matchId}/score-decision")
    @ResponseStatus(HttpStatus.CREATED)
    public ScoreDecisionView propose(@RequestHeader(value = "Authorization", required = false) String authorization,
                                     @PathVariable("groupId") Long groupId,
                                     @PathVariable("matchId") Long matchId,
                                     @Valid @RequestBody ProposeRequest request) {
        AppUser user = auth.authenticate(authorization);
        return decisions.propose(user, groupId, matchId, request.countRegularTimeOnly());
    }

    /** Голос участника тура по предложению владельца: согласен или нет. Голос окончательный. */
    @PostMapping("/matches/{matchId}/score-decision/vote")
    @ResponseStatus(HttpStatus.CREATED)
    public ScoreDecisionView vote(@RequestHeader(value = "Authorization", required = false) String authorization,
                                  @PathVariable("groupId") Long groupId,
                                  @PathVariable("matchId") Long matchId,
                                  @Valid @RequestBody VoteRequest request) {
        AppUser user = auth.authenticate(authorization);
        return decisions.vote(user, groupId, matchId, request.agree());
    }

    /** История завершённых туров: места, баллы, победители и проигравшие. */
    @GetMapping("/history")
    public List<HistoryRound> history(@RequestHeader(value = "Authorization", required = false) String authorization,
                                      @PathVariable("groupId") Long groupId) {
        AppUser user = auth.authenticate(authorization);
        return history.history(user, groupId);
    }

    /**
     * Общий зачёт группы по завершённым турам. seasonId: не указан — текущий сезон,
     * 0 — за всё время, иначе выбранный сезон.
     */
    @GetMapping("/leaderboard")
    public List<LeaderRow> leaderboard(@RequestHeader(value = "Authorization", required = false) String authorization,
                                       @PathVariable("groupId") Long groupId,
                                       @RequestParam(value = "seasonId", required = false) Long seasonId) {
        AppUser user = auth.authenticate(authorization);
        return history.leaderboard(user, groupId, seasonId);
    }

    /** Ход сезона тур за туром: линии для графика формы. */
    @GetMapping("/form")
    public SeasonReportService.FormView form(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @RequestParam(value = "seasonId", required = false) Long seasonId) {
        AppUser user = auth.authenticate(authorization);
        return reports.form(user, groupId, seasonId);
    }

    /** Итоги сезона: чемпион, лучший тур, точный счёт, серия побед. */
    @GetMapping("/finale")
    public SeasonReportService.FinaleView finale(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @RequestParam(value = "seasonId", required = false) Long seasonId) {
        AppUser user = auth.authenticate(authorization);
        return reports.finale(user, groupId, seasonId);
    }

    /** Сезоны группы: по ним режется общий зачёт. */
    @GetMapping("/seasons")
    public SeasonService.SeasonsView seasons(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId) {
        AppUser user = auth.authenticate(authorization);
        return seasons.view(user, groupId);
    }

    /** Начать новый сезон с текущей недели. Только владелец. */
    @PostMapping("/seasons")
    public SeasonService.SeasonsView startSeason(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @Valid @RequestBody SeasonRequest request) {
        AppUser user = auth.authenticate(authorization);
        return seasons.start(user, groupId, request.name());
    }

    /** Убрать сезон. Туры и итоги остаются, меняется только разбивка зачёта. */
    @DeleteMapping("/seasons/{seasonId}")
    public SeasonService.SeasonsView removeSeason(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("seasonId") Long seasonId) {
        AppUser user = auth.authenticate(authorization);
        return seasons.remove(user, groupId, seasonId);
    }

    public record SeasonRequest(@jakarta.validation.constraints.NotBlank
                                @jakarta.validation.constraints.Size(max = 60) String name) {
    }
}
