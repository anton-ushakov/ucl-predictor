package com.example.predictor.round;

import com.example.predictor.auth.AuthService;
import com.example.predictor.domain.AppUser;
import com.example.predictor.round.SelectionDtos.CompetitionDto;
import com.example.predictor.round.SelectionDtos.ManualMatchRequest;
import com.example.predictor.round.SelectionDtos.ManualMatchResult;
import com.example.predictor.round.SelectionDtos.ManualScoreRequest;
import com.example.predictor.round.SelectionDtos.SelectRequest;
import com.example.predictor.round.SelectionDtos.SelectionResult;
import com.example.predictor.round.SelectionDtos.SelectionView;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/** Турниры, отбор матчей в тур и ручные матчи. Менять состав тура может только владелец группы. */
@RestController
@RequestMapping("/api/groups/{groupId}")
public class SelectionController {

    private final AuthService auth;
    private final MatchSelectionService service;

    public SelectionController(AuthService auth, MatchSelectionService service) {
        this.auth = auth;
        this.service = service;
    }

    /** Турниры, доступные для отбора матчей. */
    @GetMapping("/competitions")
    public List<CompetitionDto> competitions(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId) {
        AppUser user = auth.authenticate(authorization);
        return service.competitions(user, groupId);
    }

    /** Включить или выключить автосостав турнира: его матчи попадают в тур сами. */
    @PutMapping("/competitions/{competitionId}/auto")
    public SelectionResult setAuto(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("competitionId") Long competitionId,
            @RequestBody SelectionDtos.AutoRequest request) {
        AppUser user = auth.authenticate(authorization);
        return service.setAuto(user, groupId, competitionId, request.enabled());
    }

    /**
     * Матчи турнира, которые можно положить в тур: что уже в нём, что можно добавить.
     *
     * Адрес с датой в пути остался прежним, чтобы старые версии приложения продолжали
     * работать: эта дата теперь просто ключ тура, и недели она не значит.
     */
    @GetMapping("/rounds/{week}/selection")
    public SelectionView selection(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("week") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate week,
            @RequestParam(value = "roundKey", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate roundKey,
            @RequestParam(value = "competitionId", required = false) Long competitionId) {
        AppUser user = auth.authenticate(authorization);
        return service.selectable(user, groupId, roundKey == null ? week : roundKey, competitionId);
    }

    /** Новый тур в неделе: отдельный зачёт и отдельная шаурма. */
    @PostMapping("/rounds")
    @ResponseStatus(HttpStatus.CREATED)
    public SelectionDtos.RoundInfo createRound(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @Valid @RequestBody SelectionDtos.NewRoundRequest request) {
        AppUser user = auth.authenticate(authorization);
        return service.createRound(user, groupId, request.title(),
                Boolean.TRUE.equals(request.friendly()));
    }

    /** Товарищеский тур: победителя считаем, шаурму — нет. */
    @PutMapping("/rounds/{roundKey}/friendly")
    public SelectionDtos.RoundInfo setFriendly(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("roundKey") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate roundKey,
            @Valid @RequestBody SelectionDtos.FriendlyRequest request) {
        AppUser user = auth.authenticate(authorization);
        return service.setFriendly(user, groupId, roundKey, request.friendly());
    }

    /** Название тура: пустое — тур снова подписан датами своих матчей. */
    @PutMapping("/rounds/{roundKey}/title")
    public SelectionDtos.RoundInfo renameRound(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("roundKey") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate roundKey,
            @Valid @RequestBody SelectionDtos.RenameRoundRequest request) {
        AppUser user = auth.authenticate(authorization);
        return service.renameRound(user, groupId, roundKey, request.title());
    }

    /** Аннулировать тур (снять итоги с зачёта) или вернуть его в зачёт. Только владелец. */
    @PutMapping("/rounds/{roundKey}/cancelled")
    public SelectionDtos.RoundInfo setCancelled(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("roundKey") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate roundKey,
            @Valid @RequestBody SelectionDtos.CancelRoundRequest request) {
        AppUser user = auth.authenticate(authorization);
        return service.setCancelled(user, groupId, roundKey, request.cancelled());
    }

    /** Аннулировать отдельный матч тура или вернуть его в зачёт. Только владелец. */
    @PutMapping("/rounds/{roundKey}/matches/{matchId}/cancelled")
    public SelectionDtos.RoundInfo setMatchCancelled(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("roundKey") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate roundKey,
            @PathVariable("matchId") Long matchId,
            @Valid @RequestBody SelectionDtos.CancelRoundRequest request) {
        AppUser user = auth.authenticate(authorization);
        return service.setMatchCancelled(user, groupId, roundKey, matchId, request.cancelled());
    }

    /** Перенести все матчи тура в другой тур вместе с прогнозами. */
    @PutMapping("/rounds/{roundKey}/move")
    public SelectionDtos.RoundInfo moveRound(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("roundKey") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate roundKey,
            @Valid @RequestBody SelectionDtos.MoveRoundRequest request) {
        AppUser user = auth.authenticate(authorization);
        return service.moveRound(user, groupId, roundKey, request.targetRoundKey(),
                request.matchIds());
    }

    /** Удалить пустой тур: лишнюю карточку, в которой нет ни одного матча. */
    @DeleteMapping("/rounds/{roundKey}")
    public SelectionDtos.RoundInfo deleteRound(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("roundKey") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate roundKey) {
        AppUser user = auth.authenticate(authorization);
        return service.deleteRound(user, groupId, roundKey);
    }

    /** Добавить отмеченные матчи в тур. Неделя тура берётся у самих матчей. */
    @PostMapping("/round-matches")
    @ResponseStatus(HttpStatus.CREATED)
    public SelectionResult add(@RequestHeader(value = "Authorization", required = false) String authorization,
                               @PathVariable("groupId") Long groupId,
                               @Valid @RequestBody SelectRequest request) {
        AppUser user = auth.authenticate(authorization);
        return service.add(user, groupId, request.matchIds(), request.roundKey());
    }

    /** Убрать матч из тура (пока на него нет прогнозов). */
    @DeleteMapping("/round-matches/{matchId}")
    public SelectionResult remove(@RequestHeader(value = "Authorization", required = false) String authorization,
                                  @PathVariable("groupId") Long groupId,
                                  @PathVariable("matchId") Long matchId) {
        AppUser user = auth.authenticate(authorization);
        return service.remove(user, groupId, matchId);
    }

    /** Добавить матч вручную: для турниров, которых нет в бесплатном тарифе источника. */
    @PostMapping("/manual-matches")
    @ResponseStatus(HttpStatus.CREATED)
    public ManualMatchResult createManual(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @Valid @RequestBody ManualMatchRequest request) {
        AppUser user = auth.authenticate(authorization);
        return service.createManual(user, groupId, request);
    }

    /** Поправить ручной матч, пока на него нет прогнозов. */
    @PutMapping("/manual-matches/{matchId}")
    public ManualMatchResult editManual(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("matchId") Long matchId,
            @Valid @RequestBody ManualMatchRequest request) {
        AppUser user = auth.authenticate(authorization);
        return service.editManual(user, groupId, matchId, request);
    }

    /** Ввести счёт ручного матча после его окончания. */
    @PostMapping("/manual-matches/{matchId}/score")
    public ManualMatchResult setScore(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("matchId") Long matchId,
            @Valid @RequestBody ManualScoreRequest request) {
        AppUser user = auth.authenticate(authorization);
        return service.setScore(user, groupId, matchId, request);
    }

    /** Ручной матч не состоялся: не учитывать его в итогах тура. */
    @PostMapping("/manual-matches/{matchId}/cancel")
    public ManualMatchResult cancelManual(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("groupId") Long groupId,
            @PathVariable("matchId") Long matchId) {
        AppUser user = auth.authenticate(authorization);
        return service.cancelManual(user, groupId, matchId);
    }
}
