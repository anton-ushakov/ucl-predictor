package com.example.predictor.group;

import com.example.predictor.auth.AuthService;
import com.example.predictor.common.AuthModeConfig;
import com.example.predictor.domain.AppUser;
import com.example.predictor.domain.PasswordReset;
import com.example.predictor.repository.PasswordResetRepository;
import java.time.Instant;
import com.example.predictor.domain.FriendGroup;
import com.example.predictor.domain.GroupMember;
import com.example.predictor.domain.GroupRole;
import com.example.predictor.domain.MatchSelection;
import com.example.predictor.domain.RevealMode;
import com.example.predictor.domain.ScoreBasis;
import com.example.predictor.domain.SubmissionMode;
import com.example.predictor.scoring.Scoring;
import com.example.predictor.domain.Tiebreaker;
import com.example.predictor.group.GroupAccess.Membership;
import com.example.predictor.repository.AppUserRepository;
import com.example.predictor.repository.FriendGroupRepository;
import com.example.predictor.repository.GroupMemberRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class GroupService {

    /** primary=true: с этой группы приложение открывается. */
    public record GroupDto(Long id, String name, String inviteCode, int memberCount, GroupRole myRole,
                           boolean primary) {
    }

    /** helper=true: участник может собирать состав тура, когда группа это разрешила. */
    /** leader — жёлтая майка (лидер сезона), lastWinner — красная (выиграл последний тур). */
    public record MemberDto(Long userId, String username, String badge, GroupRole role,
                            boolean helper, boolean leader, boolean lastWinner,
                            /** Всегда вне конкурса: баллы в зачёт сезона, шаурма мимо. */
                            boolean alwaysExhibition,
                            /**
                             * Кто вносит прогнозы за него, если не он сам: имя для показа
                             * всем и признак «это я» — по нему приложение и предлагает
                             * сделать прогноз за подопечного.
                             */
                            String proxyName, boolean proxyMine) {
    }

    /**
     * countExtraTime / countPenalties: прибавлять ли к счёту (который прогнозируют) голы добавочного
     * времени и серии пенальти. Основное время считается всегда.
     */
    public record SettingsDto(int lockMinutesBefore, List<String> tiebreakers, RevealMode revealMode,
                              boolean countExtraTime, boolean countPenalties,
                              SubmissionMode submissionMode,
                              int exactScorePoints, int goalDiffPoints, int outcomePoints,
                              String scoringDescription, boolean useRussianNames,
                              boolean jokerEnabled, MatchSelection matchSelection,
                              /** Подборка «Топ-матчи» из пяти больших чемпионатов. */
                              boolean topMatches,
                              /** Сколько матчей должно быть в туре подборки. */
                              int topMatchesMin) {
    }

    /**
     * Временный пароль, выданный участнику владельцем группы. Пароль показывается один раз:
     * передайте его участнику лично, при первом входе приложение попросит задать свой.
     */
    public record ResetPasswordDto(Long userId, String username, String temporaryPassword, String message) {
    }

    public record OptionDto(String code, String description) {
    }

    public record GroupDetailDto(Long id, String name, String inviteCode, GroupRole myRole,
                                 List<MemberDto> members, SettingsDto settings,
                                 List<OptionDto> availableTiebreakers, List<OptionDto> availableRevealModes,
                                 List<OptionDto> availableSubmissionModes,
                                 List<OptionDto> availableMatchSelections, String settingsNote,
                                 /** Сколько сообщений в чате группы участник ещё не читал. */
                                 long chatUnread,
                                 /** Сколько идущих голосований ждёт его голоса. */
                                 long pollsWaiting) {
    }

    private static final String SETTINGS_NOTE =
            "Изменения настроек действуют на туры (недели), на которые в группе ещё никто не сохранил прогноз. "
                    + "Для остальных туров правила зафиксированы.";

    private final FriendGroupRepository groups;
    private final GroupMemberRepository members;
    private final AppUserRepository users;
    private final GroupAccess access;
    private final AuthModeConfig authMode;
    private final AuthService auth;
    private final PasswordResetRepository passwordResets;
    private final com.example.predictor.round.LeaderService leaderService;
    private final com.example.predictor.chat.ChatService chat;
    private final com.example.predictor.repository.GroupPollRepository polls;

    public GroupService(FriendGroupRepository groups, GroupMemberRepository members,
                        AppUserRepository users, GroupAccess access, AuthModeConfig authMode,
                        AuthService auth, PasswordResetRepository passwordResets,
                        com.example.predictor.round.LeaderService leaderService,
                        com.example.predictor.chat.ChatService chat,
                        com.example.predictor.repository.GroupPollRepository polls) {
        this.chat = chat;
        this.polls = polls;
        this.leaderService = leaderService;
        this.authMode = authMode;
        this.auth = auth;
        this.passwordResets = passwordResets;
        this.groups = groups;
        this.members = members;
        this.users = users;
        this.access = access;
    }

    /** В простом режиме кода приглашения нет: вступают по приглашению или заявке. */
    private String visibleInviteCode(FriendGroup group) {
        return authMode.requestsEnabled() ? null : group.getInviteCode();
    }

    @Transactional
    public GroupDto create(AppUser current, String name) {
        FriendGroup group = groups.save(new FriendGroup(name.trim(), uniqueInviteCode()));
        members.save(new GroupMember(group, users.getReferenceById(current.getId()), GroupRole.OWNER));
        return new GroupDto(group.getId(), group.getName(), visibleInviteCode(group), 1,
                GroupRole.OWNER, group.getId().equals(current.getPrimaryGroupId()));
    }

    @Transactional
    public GroupDto join(AppUser current, String inviteCode) {
        authMode.requireInviteCodes();
        String code = inviteCode.trim().toUpperCase(Locale.ROOT);
        FriendGroup group = groups.findByInviteCode(code)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Группа с таким кодом не найдена"));
        GroupRole role = members.findMembership(group.getId(), current.getId())
                .map(GroupMember::getRole)
                .orElse(null);
        if (role == null) {
            members.save(new GroupMember(group, users.getReferenceById(current.getId()), GroupRole.MEMBER));
            role = GroupRole.MEMBER;
        }
        return new GroupDto(group.getId(), group.getName(), visibleInviteCode(group),
                (int) members.countInGroup(group.getId()), role,
                group.getId().equals(current.getPrimaryGroupId()));
    }

    @Transactional(readOnly = true)
    public List<GroupDto> myGroups(AppUser current) {
        List<GroupDto> result = new ArrayList<>();
        for (GroupMember m : members.findAllOfUser(current.getId())) {
            FriendGroup g = m.getGroup();
            result.add(new GroupDto(g.getId(), g.getName(), visibleInviteCode(g),
                    (int) members.countInGroup(g.getId()), m.getRole(),
                    g.getId().equals(current.getPrimaryGroupId())));
        }
        return result;
    }

    /**
     * Делает группу основной: с неё приложение будет открываться. groupId=null — снова
     * показывать список групп.
     *
     * Выбор хранится у участника, а не на телефоне: группа останется той же и после
     * переустановки приложения. Чужую группу основной не сделать — сначала в неё нужно
     * вступить.
     */
    @Transactional
    public List<GroupDto> setPrimary(AppUser current, Long groupId) {
        if (groupId != null) {
            access.require(current, groupId);
        }
        AppUser user = users.findById(current.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Участник не найден"));
        user.setPrimaryGroupId(groupId);
        users.save(user);
        current.setPrimaryGroupId(groupId);
        return myGroups(current);
    }

    @Transactional(readOnly = true)
    public GroupDetailDto detail(AppUser current, Long groupId) {
        Membership ms = access.require(current, groupId);
        FriendGroup g = ms.group();
        // майки: жёлтая у лидера сезона, красная у победителя последнего тура
        com.example.predictor.round.LeaderService.Jerseys jerseys = leaderService.jerseys(groupId);
        List<GroupMember> all = members.findAllWithUser(g.getId());
        Map<Long, String> names = new HashMap<>();
        for (GroupMember m : all) {
            names.put(m.getUser().getId(), m.getUser().getUsername());
        }
        List<MemberDto> memberDtos = all.stream()
                .map(m -> new MemberDto(m.getUser().getId(), m.getUser().getUsername(),
                        m.getUser().getBadge(), m.getRole(), m.isHelper(),
                        jerseys.leader(m.getUser().getId()),
                        jerseys.lastWinner(m.getUser().getId()),
                        m.isAlwaysExhibition(),
                        m.getProxyBy() == null ? null : names.get(m.getProxyBy()),
                        current.getId().equals(m.getProxyBy())))
                .toList();
        SettingsDto settings = new SettingsDto(g.getLockMinutesBefore(),
                g.tiebreakerList().stream().map(Enum::name).toList(), g.getRevealMode(),
                g.scoreBasis().extraTime(), g.scoreBasis().penalties(), g.getSubmissionMode(),
                g.scoring().exactScorePoints(), g.scoring().goalDiffPoints(),
                g.scoring().outcomePoints(), g.scoring().describe(), g.isUseRussianNames(),
                g.isJokerEnabled(), g.getMatchSelection(), g.isTopMatches(),
                g.getTopMatchesMin());
        List<OptionDto> tiebreakerOptions = Arrays.stream(Tiebreaker.values())
                .map(t -> new OptionDto(t.name(), t.getDescription())).toList();
        List<OptionDto> revealOptions = Arrays.stream(RevealMode.values())
                .map(r -> new OptionDto(r.name(), r.getDescription())).toList();
        List<OptionDto> submissionOptions = Arrays.stream(SubmissionMode.values())
                .map(m -> new OptionDto(m.name(), m.getDescription())).toList();
        List<OptionDto> selectionOptions = Arrays.stream(MatchSelection.values())
                .map(m -> new OptionDto(m.name(), m.getDescription())).toList();
        return new GroupDetailDto(g.getId(), g.getName(), visibleInviteCode(g), ms.member().getRole(),
                memberDtos, settings, tiebreakerOptions, revealOptions, submissionOptions,
                selectionOptions, SETTINGS_NOTE, chat.unread(groupId, current.getId()),
                polls.countWaitingFor(groupId, current.getId(), java.time.Instant.now()));
    }

    /** Только владелец. Прогнозы это не затрагивает: их не может изменить никто. */
    @Transactional
    public SettingsDto updateSettings(AppUser current, Long groupId, int lockMinutesBefore,
                                      List<String> tiebreakerNames, RevealMode revealMode,
                                      ScoreBasis scoreBasis, SubmissionMode submissionMode,
                                      Scoring scoring, boolean useRussianNames,
                                      boolean jokerEnabled, MatchSelection matchSelection,
                                      boolean topMatches, int topMatchesMin) {
        Membership ms = access.requireOwner(current, groupId);
        FriendGroup group = ms.group();

        if (lockMinutesBefore < 0 || lockMinutesBefore > 1440) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Закрытие приёма: от 0 до 1440 минут до начала матча");
        }
        if (topMatchesMin < 1 || topMatchesMin > 30) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Матчей в туре подборки: от 1 до 30");
        }
        List<Tiebreaker> tiebreakers = new ArrayList<>();
        for (String name : tiebreakerNames) {
            Tiebreaker t;
            try {
                t = Tiebreaker.valueOf(name.trim());
            } catch (IllegalArgumentException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Неизвестный показатель: " + name);
            }
            if (tiebreakers.contains(t)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Показатель указан дважды: " + name);
            }
            tiebreakers.add(t);
        }

        group.changeSettings(lockMinutesBefore, tiebreakers, revealMode, scoreBasis, submissionMode,
                scoring, useRussianNames, jokerEnabled, matchSelection, topMatches, topMatchesMin);
        groups.save(group);
        return new SettingsDto(lockMinutesBefore, tiebreakers.stream().map(Enum::name).toList(), revealMode,
                scoreBasis.extraTime(), scoreBasis.penalties(), submissionMode,
                scoring.exactScorePoints(), scoring.goalDiffPoints(), scoring.outcomePoints(),
                scoring.describe(), useRussianNames, jokerEnabled, matchSelection, topMatches,
                topMatchesMin);
    }

    /**
     * Назначить или снять помощника: он сможет собирать состав тура, когда владельца нет рядом.
     * Отмечает только владелец.
     */
    @Transactional
    public MemberDto setHelper(AppUser current, Long groupId, Long userId, boolean helper) {
        access.requireOwner(current, groupId);
        GroupMember member = members.findMembership(groupId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "В этой группе нет такого участника"));
        member.setHelper(helper);
        members.save(member);
        // майки здесь не нужны: ответ про одну роль, экран перечитает список целиком
        return new MemberDto(userId, member.getUser().getUsername(), member.getUser().getBadge(),
                member.getRole(), member.isHelper(), false, false,
                member.isAlwaysExhibition(), null, current.getId().equals(member.getProxyBy()));
    }

    /**
     * Отметить участника как всегда играющего вне конкурса. Это договорённость компании,
     * а не личная настройка, поэтому отмечает владелец.
     */
    @Transactional
    public MemberDto setAlwaysExhibition(AppUser current, Long groupId, Long userId,
                                         boolean always) {
        access.requireOwner(current, groupId);
        GroupMember member = members.findMembership(groupId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "В этой группе нет такого участника"));
        member.setAlwaysExhibition(always);
        members.save(member);
        return new MemberDto(userId, member.getUser().getUsername(), member.getUser().getBadge(),
                member.getRole(), member.isHelper(), false, false, always, null,
                current.getId().equals(member.getProxyBy()));
    }

    /**
     * Разрешить владельцу вносить прогнозы за участника.
     *
     * Это для подопечных учёток — скажем, для бота, который играет вне конкурса: его
     * прогноз всё равно набирает владелец, и выходить ради этого из своей учётки глупо.
     * Отмечает только владелец и только на себя: назначить вносящим кого-то третьего
     * нельзя, иначе это стало бы способом раздать чужие прогнозы по рукам. Кто внёс
     * прогноз, видно в туре всем — спрятать это нельзя.
     */
    @Transactional
    public MemberDto setProxy(AppUser current, Long groupId, Long userId, boolean on) {
        access.requireOwner(current, groupId);
        if (current.getId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Свои прогнозы вы и так вносите сами");
        }
        GroupMember member = members.findMembership(groupId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "В этой группе нет такого участника"));
        if (member.getRole() == GroupRole.OWNER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "За владельца группы прогнозы не вносят");
        }
        member.setProxyBy(on ? current.getId() : null);
        members.save(member);
        return new MemberDto(userId, member.getUser().getUsername(), member.getUser().getBadge(),
                member.getRole(), member.isHelper(), false, false,
                member.isAlwaysExhibition(),
                on ? current.getUsername() : null, on);
    }

    /**
     * Переименование группы. Доступно владельцу: название видят все участники,
     * поэтому менять его по своему вкусу могут не все.
     */
    @Transactional
    public GroupDto rename(AppUser current, Long groupId, String name) {
        Membership ms = access.requireOwner(current, groupId);
        String clean = name == null ? "" : name.trim();
        if (clean.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Название не может быть пустым");
        }
        if (clean.length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Название слишком длинное");
        }
        FriendGroup group = ms.group();
        group.rename(clean);
        groups.save(group);
        return new GroupDto(group.getId(), group.getName(), visibleInviteCode(group),
                (int) members.countInGroup(group.getId()), GroupRole.OWNER,
                group.getId().equals(current.getPrimaryGroupId()));
    }

    /**
     * Владелец группы сбрасывает пароль участнику, который его забыл и не может войти.
     * Чужие прогнозы это не открывает и не меняет: изменить сохранённый прогноз не может никто.
     * Но временный пароль даёт вход в учётную запись участника, поэтому передавайте его лично,
     * а участник пусть сразу задаст свой пароль.
     */
    @Transactional
    public ResetPasswordDto resetMemberPassword(AppUser current, Long groupId, Long userId) {
        access.requireOwner(current, groupId);
        if (userId.equals(current.getId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Свой пароль меняйте в настройках: для этого нужен текущий пароль или код восстановления");
        }
        GroupMember member = members.findMembership(groupId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "В этой группе нет такого участника"));
        String temporary = auth.resetPassword(userId);
        passwordResets.save(new PasswordReset(userId, groupId, current.getId(), Instant.now()));
        return new ResetPasswordDto(userId, member.getUser().getUsername(), temporary,
                "Передайте пароль участнику лично. Все его входы отозваны, при первом входе "
                        + "приложение попросит задать свой пароль.");
    }

    @Transactional
    public GroupDto regenerateInviteCode(AppUser current, Long groupId) {
        authMode.requireInviteCodes();
        Membership ms = access.requireOwner(current, groupId);
        FriendGroup group = ms.group();
        group.changeInviteCode(uniqueInviteCode());
        groups.save(group);
        return new GroupDto(group.getId(), group.getName(), visibleInviteCode(group),
                (int) members.countInGroup(group.getId()), GroupRole.OWNER,
                group.getId().equals(current.getPrimaryGroupId()));
    }

    private String uniqueInviteCode() {
        String code;
        do {
            code = InviteCodes.generate();
        } while (groups.existsByInviteCode(code));
        return code;
    }
}
