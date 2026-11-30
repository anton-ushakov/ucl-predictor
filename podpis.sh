#!/bin/sh
# ============================================================
# Чем подписаны выложенные сборки.
#
#   ./podpis.sh
#
# Android ставит обновление поверх только если новая сборка подписана тем же ключом,
# что и установленная. Сменился ключ или сборка не подписана вовсе — установка падает
# с «Возникла проблема с файлом приложения». По самому сообщению причину не отличить
# от битого файла, поэтому смотрим подписи всех выложенных версий разом.
#
# Файлы лежат в docker-томе, поэтому их сначала копируем к себе во временную папку.
# ============================================================

set -e
cd "$(dirname "$0")"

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
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

echo "Забираю сборки с сервера ($FILE)..."
docker compose -f "$FILE" cp app:/app/releases "$TMP/releases" >/dev/null

python3 tools/apk_podpis.py "$TMP/releases"

# Какому номеру сборки какая версия соответствует: файлы названы по versionCode, а
# друзья говорят «у меня 3.0». Заодно видно, когда сборку выложили.
echo "Выложенные версии:"
docker compose -f "$FILE" exec -T db psql -U predictor -d ucl_predictor -P pager=off -c \
    'SELECT version_code AS "код", version_name AS "версия",
            to_char(created_at, $$DD.MM.YYYY HH24:MI$$) AS "выложена",
            size_bytes AS "байт"
       FROM app_releases ORDER BY version_code;'
