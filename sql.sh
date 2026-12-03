#!/bin/sh
# ============================================================
# Запрос к живой базе — той, с которой работает сервер.
#
#   ./sql.sh                          — открыть psql и спрашивать руками
#   ./sql.sh "SELECT ..."             — выполнить один запрос
#   ./sql.sh --itogi                  — итоги туров: баллы, показатели, кто купил шаурму
#   ./sql.sh --pravila                — какие правила заморожены у каждого тура
#   ./sql.sh --matchi                 — матчи за сутки: статус, счёт и когда их трогали
#   ./sql.sh --forma                  — почему в таблицах турниров не у всех видна форма
#   ./sql.sh --tur                    — состав ближайших туров: матчи, туры чемпионатов
#   ./sql.sh --prognozy               — кто что загадал в ближайших турах
#   ./sql.sh --vstrechi               — личные встречи: сколько их прислал источник
#   ./sql.sh --ochki                  — сыгранные матчи идущих туров: чей прогноз сколько дал
#   ./sql.sh --oshibki                — падения приложения на телефонах
#
# Зачем скрипт: порт базы наружу не открыт — её видит только приложение, —
# поэтому pgAdmin с ноутбука подключается не к ней, а к своей, местной. Старые
# данные с этапа проверки лежат как раз там. Здесь же psql запускается внутри
# контейнера, и видно именно то, с чем работает сервер.
# ============================================================

set -e
cd "$(dirname "$0")"

# Какой compose-файл сейчас работает: домашний ноутбук или арендованный сервер
compose_file() {
    if [ -n "$COMPOSE" ]; then
        echo "$COMPOSE"
        return
    fi
    if docker compose -f docker-compose.home.yml ps --status running --services 2>/dev/null \
        | grep -q '^db$'; then
        echo docker-compose.home.yml
    else
        echo docker-compose.yml
    fi
}

FILE=$(compose_file)

ITOGI='SELECT g.name AS "группа", r.round_week AS "тур", u.username AS "кто",
       r.place AS "место", r.points AS "баллы", r.exact_scores AS "точных",
       r.goal_diff_hits AS "разниц", r.goal_error AS "ошибка",
       r.submitted_at AS "сохранил", r.winner AS "выиграл", r.loser AS "купил",
       r.tiebreakers AS "показатели тура"
FROM round_results r
JOIN app_users u ON u.id = r.user_id
JOIN friend_groups g ON g.id = r.group_id
ORDER BY r.round_week DESC, g.name, r.place;'

PRAVILA='SELECT g.name AS "группа", r.round_week AS "тур", r.tiebreakers AS "показатели",
       r.lock_minutes_before AS "закрытие за, мин", r.frozen_at AS "заморожены"
FROM round_rules r
JOIN friend_groups g ON g.id = r.group_id
ORDER BY r.round_week DESC;'

# «Показатели сейчас» рядом с замороженными: видно, что настройки меняли после начала тура
SEYCHAS='SELECT name AS "группа", tiebreakers AS "показатели сейчас"
FROM friend_groups ORDER BY id;'

# Счёт не появился — смотреть надо сюда: что сервер успел записать и из какого источника
MATCHI='SELECT m.kickoff_at AS "начало", c.short_name AS "турнир",
       m.home_team AS "хозяева", m.away_team AS "гости", m.status AS "статус",
       m.home_score AS "х", m.away_score AS "г",
       m.live_home AS "х сейчас", m.live_away AS "г сейчас", m.source AS "источник"
FROM matches m
LEFT JOIN competitions c ON c.id = m.competition_id
-- make_interval вместо interval: одинарные кавычки внутри такой строки sh не сохраняет
WHERE m.kickoff_at > now() - make_interval(hours => 30)
  AND m.kickoff_at < now() + make_interval(hours => 6)
ORDER BY m.kickoff_at;'

# Форма в таблице берётся так: что прислал источник, иначе считаем по своим матчам.
# Здесь видно по каждому турниру, сколько строк без формы от источника и сколько у нас
# вообще лежит сыгранных матчей этого турнира — без них форму взять неоткуда.
FORMA='SELECT c.short_name AS "турнир",
       count(*) AS "строк в таблице",
       count(*) FILTER (WHERE s.form IS NOT NULL AND length(s.form) > 0)
           AS "форма от источника",
       count(*) FILTER (WHERE EXISTS (
           SELECT 1 FROM matches m
            WHERE m.competition_id = s.competition_id AND m.status = $$FINISHED$$
              AND m.home_score IS NOT NULL
              AND (m.home_team_id = s.team_external_id
                   OR m.away_team_id = s.team_external_id))) AS "найдём по номеру",
       count(*) FILTER (WHERE EXISTS (
           SELECT 1 FROM matches m
            WHERE m.competition_id = s.competition_id AND m.status = $$FINISHED$$
              AND m.home_score IS NOT NULL
              AND (m.home_team = s.team_name
                   OR m.away_team = s.team_name))) AS "находили по названию",
       (SELECT count(*) FROM matches m
         WHERE m.competition_id = c.id AND m.status = $$FINISHED$$
           AND m.home_score IS NOT NULL) AS "наших сыгранных матчей"
FROM competition_standings s
JOIN competitions c ON c.id = s.competition_id
GROUP BY c.id, c.short_name
ORDER BY c.short_name;'

# Что лежит в ближайших турах: из какого турнира матч и какой у него номер тура.
# По этому и видно, если номер тура у источника разошёлся с действительностью.
TUR='SELECT rm.round_week AS "тур группы", g.name AS "группа", c.short_name AS "турнир",
       m.matchday AS "тур турнира",
       m.home_team || $$ - $$ || m.away_team AS "матч",
       to_char(m.kickoff_at AT TIME ZONE $$Europe/Moscow$$, $$DD.MM HH24:MI$$) AS "начало",
       m.status AS "статус",
       CASE WHEN rm.cancelled THEN $$аннулирован$$ ELSE $$$$ END AS "отметка"
FROM round_matches rm
JOIN matches m ON m.id = rm.match_id
JOIN friend_groups g ON g.id = rm.group_id
LEFT JOIN competitions c ON c.id = m.competition_id
WHERE rm.round_week >= current_date - 7
ORDER BY rm.round_week, m.kickoff_at;'

# Прогнозы ближайших туров вместе с туром, в котором матч лежит сейчас: по ним видно,
# не потерялся ли прогноз при переносе матча из тура в тур.
PROGNOZY='SELECT rm.round_week AS "тур", u.username AS "кто",
       m.home_team || $$ - $$ || m.away_team AS "матч",
       p.home_goals || $$:$$ || p.away_goals AS "прогноз",
       to_char(p.created_at, $$DD.MM HH24:MI$$) AS "сохранён"
FROM predictions p
JOIN app_users u ON u.id = p.user_id
JOIN matches m ON m.id = p.match_id
LEFT JOIN round_matches rm ON rm.match_id = p.match_id AND rm.group_id = p.group_id
WHERE m.kickoff_at >= now() - interval $$7 days$$
ORDER BY rm.round_week NULLS FIRST, m.kickoff_at, u.username;'

# Время всюду московское: в нём живут и сервер (app.timezone), и приложение, так что
# числа в терминале совпадают с тем, что видно на экране тура.
# Личные встречи, какие прислал источник: сколько их у каждого матча и когда спросили.
# Мы просим десять последних; меньше — значит, больше у источника нет.
VSTRECHI='SELECT m.home_team || $$ - $$ || m.away_team AS "матч",
       to_char(m.kickoff_at AT TIME ZONE $$Europe/Moscow$$, $$DD.MM HH24:MI$$) AS "начало",
       h.total AS "встреч",
       h.home_wins AS "побед первой", h.draws AS "ничьих", h.away_wins AS "побед второй",
       h.total_goals AS "голов всего",
       round(h.total_goals::numeric / nullif(h.total, 0), 1) AS "в среднем",
       to_char(h.updated_at AT TIME ZONE $$Europe/Moscow$$, $$DD.MM HH24:MI$$) AS "спросили"
FROM match_head2head h
JOIN matches m ON m.id = h.match_id
WHERE m.kickoff_at >= now() - interval $$2 days$$
ORDER BY m.kickoff_at;'

# Кто сколько набрал на уже сыгранных матчах тура, который ещё идёт. Итогов у такого тура
# нет — они подводятся, когда сыграны все матчи, — поэтому баллы считаем прямо здесь:
# точный счёт 3, угаданный исход 1. Берём счёт основного времени: в чемпионатах другого и
# не бывает, а туры с добавочным временем видно по ./sql.sh --pravila.
OCHKI='SELECT to_char(m.kickoff_at AT TIME ZONE $$Europe/Moscow$$, $$DD.MM HH24:MI$$) AS "матч сыгран",
       m.home_team || $$ - $$ || m.away_team AS "матч",
       m.home_score || $$:$$ || m.away_score AS "счёт",
       u.username AS "кто",
       p.home_goals || $$:$$ || p.away_goals AS "прогноз",
       CASE WHEN p.home_goals = m.home_score AND p.away_goals = m.away_score THEN 3
            WHEN sign(p.home_goals - p.away_goals)
                 = sign(m.home_score - m.away_score) THEN 1
            ELSE 0 END AS "баллы"
FROM predictions p
JOIN matches m ON m.id = p.match_id
JOIN app_users u ON u.id = p.user_id
LEFT JOIN round_matches rm ON rm.match_id = p.match_id AND rm.group_id = p.group_id
WHERE m.status = $$FINISHED$$
  AND m.home_score IS NOT NULL
  AND m.kickoff_at >= now() - interval $$4 days$$
  AND coalesce(rm.cancelled, false) = false
ORDER BY m.kickoff_at, 6 DESC, u.username;'

# Падения приложения, свежие сверху. Стектрейс длинный, поэтому показываем первые строки:
# по ним обычно всё понятно, а целиком его видно запросом по номеру отчёта.
OSHIBKI='SELECT e.id AS "№",
       to_char(e.created_at AT TIME ZONE $$Europe/Moscow$$, $$DD.MM HH24:MI$$) AS "прислан",
       coalesce(u.username, $$-$$) AS "кто",
       coalesce(e.version_name, $$?$$) AS "версия",
       coalesce(e.device, $$?$$) || $$ / $$ || coalesce(e.android, $$?$$) AS "телефон",
       left(e.message, 90) AS "ошибка"
FROM app_errors e
LEFT JOIN app_users u ON u.id = e.user_id
ORDER BY e.created_at DESC
LIMIT 30;'

QUERY2=""
case "$1" in
    --itogi)   QUERY="$ITOGI" ;;
    --matchi)  QUERY="$MATCHI" ;;
    --forma)   QUERY="$FORMA" ;;
    --tur)     QUERY="$TUR" ;;
    --prognozy) QUERY="$PROGNOZY" ;;
    --vstrechi) QUERY="$VSTRECHI" ;;
    --ochki) QUERY="$OCHKI" ;;
    --oshibki) QUERY="$OSHIBKI" ;;
    --pravila) QUERY="$PRAVILA"; QUERY2="$SEYCHAS" ;;
    "")        QUERY="" ;;
    *)         QUERY="$1" ;;
esac

if [ -z "$QUERY" ]; then
    # руками: выход — \q
    docker compose -f "$FILE" exec db psql -U predictor -d ucl_predictor
    exit 0
fi

# каждый запрос своим -c: с несколькими командами в одной строке psql печатает только последнюю
if [ -n "$QUERY2" ]; then
    docker compose -f "$FILE" exec -T db \
        psql -U predictor -d ucl_predictor -P pager=off -c "$QUERY" -c "$QUERY2"
else
    docker compose -f "$FILE" exec -T db \
        psql -U predictor -d ucl_predictor -P pager=off -c "$QUERY"
fi
