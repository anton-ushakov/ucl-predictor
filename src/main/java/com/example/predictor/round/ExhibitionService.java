package com.example.predictor.round;

import com.example.predictor.domain.AppUser;
import com.example.predictor.domain.FootballMatch;
import com.example.predictor.domain.GroupMember;
import com.example.predictor.domain.RoundExhibition;
import com.example.predictor.group.GroupAccess;
import com.example.predictor.group.GroupAccess.Membership;
import com.example.predictor.group.RulesService;
import com.example.predictor.repository.GroupMemberRepository;
import com.example.predictor.repository.RoundExhibitionRepository;
import com.example.predictor.repository.RoundResultRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Участие вне конкурса: баллы идут в зачёт сезона, шаурма — мимо.
 *
 * Решение принимается двумя способами. На тур — сам участник, пока тур ещё открыт для
 * прогнозов: после закрытия видно, как идут матчи, и выйти из конкурса, поняв, что тур
 * не задался, — то же самое, что отказаться платить, проиграв. И постоянно — отметкой в
 * составе группы: для того, кто шаурму купить или съесть не может, выбор один и тот же
 * всегда, и отмечать его каждый тур бессмысленно.
 */
@Service
public class ExhibitionService {

    public record Answer(boolean exhibition, String message) {
    }

    private final GroupAccess access;
    private final RoundExhibitionRepository exhibition;
    private final RoundResultRepository results;
    private final GroupMemberRepository members;
    private final RoundMatches roundMatches;
    private final RulesService rules;

    public ExhibitionService(GroupAccess access, RoundExhibitionRepository exhibition,
                             RoundResultRepository results, GroupMemberRepository members,
                             RoundMatches roundMatches, RulesService rules) {
        this.access = access;
        this.exhibition = exhibition;
        this.results = results;
        this.members = members;
        this.roundMatches = roundMatches;
        this.rules = rules;
    }

    /** Кто в этом туре играет вне конкурса: и выбравшие на тур, и постоянные. */
    @Transactional(readOnly = true)
    public Set<Long> of(Long groupId, LocalDate roundKey) {
        Set<Long> ids = new HashSet<>(members.findAlwaysExhibition(groupId));
        for (RoundExhibition row : exhibition.findByGroupIdAndRoundKey(groupId, roundKey)) {
            ids.add(row.getUserId());
        }
        return ids;
    }

    /** Кто вне конкурса всегда: их незачем считать в туре — это не новость. */
    @Transactional(readOnly = true)
    public Set<Long> alwaysOf(Long groupId) {
        return new HashSet<>(members.findAlwaysExhibition(groupId));
    }

    /**
     * Сколько человек выбрали «вне конкурса» в каждом туре. Постоянные здесь не считаются:
     * их решение не новость, и выводить «1 вне конкурса» в каждом туре бессмысленно.
     */
    @Transactional(readOnly = true)
    public Map<LocalDate, Integer> chosenByRound(Long groupId) {
        Set<Long> always = alwaysOf(groupId);
        Map<LocalDate, Integer> counts = new HashMap<>();
        for (RoundExhibition row : exhibition.findByGroupId(groupId)) {
            if (!always.contains(row.getUserId())) {
                counts.merge(row.getRoundKey(), 1, Integer::sum);
            }
        }
        return counts;
    }

    @Transactional
    public Answer set(AppUser user, Long groupId, LocalDate roundKey, boolean out) {
        Membership ms = access.require(user, groupId);
        if (ms.member().isAlwaysExhibition()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Вы играете вне конкурса всегда. Это снимается в составе группы, "
                            + "а не в отдельном туре");
        }
        if (results.existsByGroupIdAndRoundWeek(groupId, roundKey)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Итоги тура уже подведены: решать про шаурму задним числом поздно");
        }
        if (!openForChoice(ms, roundKey)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Тур уже закрыт для прогнозов: решение про шаурму меняется только до "
                            + "начала матчей");
        }
        RoundExhibition row = exhibition
                .findByGroupIdAndRoundKeyAndUserId(groupId, roundKey, user.getId()).orElse(null);
        if (out && row == null) {
            exhibition.save(new RoundExhibition(groupId, roundKey, user.getId(), Instant.now()));
        } else if (!out && row != null) {
            exhibition.delete(row);
        }
        return new Answer(out, out
                ? "Играете вне конкурса: баллы пойдут в зачёт сезона, шаурма вас не коснётся"
                : "Играете на шаурму вместе со всеми");
    }

    /**
     * Отметить участника как постоянно играющего вне конкурса. Меняет владелец группы:
     * это договорённость всей компании, а не личная настройка.
     */
    @Transactional
    public Answer setAlways(AppUser current, Long groupId, Long userId, boolean always) {
        access.requireOwner(current, groupId);
        GroupMember member = members.findMembership(groupId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Такого участника в группе нет"));
        member.setAlwaysExhibition(always);
        members.save(member);
        String name = member.getUser().getUsername();
        return new Answer(always, always
                ? name + " играет вне конкурса: баллы идут в зачёт сезона, шаурма мимо"
                : name + " снова играет на шаурму вместе со всеми");
    }

    /**
     * Тур ещё открыт для прогнозов хотя бы по одному матчу.
     *
     * Та же граница, что и у прогнозов: пока можно поставить счёт, можно и передумать
     * насчёт шаурмы. Когда матчи начались, оба решения уже приняты окончательно.
     */
    private boolean openForChoice(Membership ms, LocalDate roundKey) {
        List<FootballMatch> all = roundMatches.forRound(ms.group().getId(), roundKey);
        if (all.isEmpty()) {
            return true;
        }
        RulesService.Rules r = rules.rulesFor(ms.group(), roundKey);
        Instant now = Instant.now();
        for (FootballMatch m : all) {
            if (m.getKickoffAt() != null && now.isBefore(r.lockAt(m.getKickoffAt()))) {
                return true;
            }
        }
        return false;
    }
}
