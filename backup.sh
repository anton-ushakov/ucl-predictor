#!/bin/sh
# ============================================================
# Резервная копия базы.
#
#   ./backup.sh            — сделать копию
#   ./backup.sh --list     — показать, что уже сохранено
#   ./backup.sh --kuda     — проверить вторую папку для копий, не делая копию
#
# Копии лежат в папке backups рядом с проектом, хранятся последние 14.
# Самая свежая всегда доступна как backups/latest.sql.gz — её удобно
# забирать на другой компьютер.
#
# Вторая папка (флешка в роутере, внешний диск) задаётся в backup.env рядом со
# скриптом — его нет в git, потому что у каждой машины она своя:
#
#   COPY_TO=/mnt/tp-share/shaurma      # куда класть вторую копию
#   COPY_KEEP=8                        # сколько там хранить (по умолчанию 8)
#
# Копия на том же диске спасает от неудачного обновления, но не от смерти диска,
# поэтому вторая папка должна лежать на другом устройстве. Если она недоступна
# (флешку вынули, роутер перезагружается), скрипт скажет об этом и всё равно
# завершится успешно: копия на диске уже сделана, и ночная задача не должна падать
# из-за флешки.
#
# Каждую ночь это делается само, если добавить строку в crontab (см. ДОМА.md).
# ============================================================

set -e
cd "$(dirname "$0")"

KEEP=14
DIR=backups
COPY_TO=""
COPY_KEEP=8

if [ -f backup.env ]; then
    . ./backup.env
fi

# Кладём копию во вторую папку, если она задана и доступна. Отдельной функцией,
# потому что это же нужно и для проверки ./backup.sh --kuda.
copy_aside() {
    source_file="$1"
    if [ -z "$COPY_TO" ]; then
        echo "Вторая папка не задана: добавьте COPY_TO в backup.env рядом со скриптом."
        return 0
    fi
    if [ ! -d "$COPY_TO" ]; then
        echo "Вторая папка $COPY_TO не найдена — копию туда не положили." >&2
        echo "Проверьте, подключено ли устройство:  ls -l $COPY_TO" >&2
        return 0
    fi
    if ! touch "$COPY_TO/.proba" 2>/dev/null; then
        echo "В папку $COPY_TO не записать — копию туда не положили." >&2
        echo "Похоже, устройство подключено только для чтения или отвалилось." >&2
        return 0
    fi
    rm -f "$COPY_TO/.proba"
    if [ -z "$source_file" ]; then
        echo "Вторая папка $COPY_TO на месте, запись работает."
        return 0
    fi
    cp "$source_file" "$COPY_TO/" || {
        echo "Не удалось скопировать в $COPY_TO — копия на диске всё равно сделана." >&2
        return 0
    }
    cp "$source_file" "$COPY_TO/latest.sql.gz" 2>/dev/null || true
    # На флешке места меньше, чем на диске, поэтому и копий там держим меньше
    ls -1t "$COPY_TO"/ucl-*.sql.gz 2>/dev/null | tail -n +$((COPY_KEEP + 1)) | xargs -r rm --
    echo "Вторая копия: $COPY_TO/$(basename "$source_file")"
}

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

if [ "$1" = "--list" ]; then
    ls -lh "$DIR"/ucl-*.sql.gz 2>/dev/null || echo "Копий пока нет"
    if [ -n "$COPY_TO" ]; then
        echo
        echo "Вторая папка $COPY_TO:"
        ls -lh "$COPY_TO"/ucl-*.sql.gz 2>/dev/null || echo "  копий там нет"
    fi
    exit 0
fi

if [ "$1" = "--kuda" ]; then
    copy_aside ""
    exit 0
fi

mkdir -p "$DIR"
name="$DIR/ucl-$(date +%Y-%m-%d-%H%M).sql.gz"

# Пишем во временный файл: неудачную копию нельзя класть вместо удачной
tmp="$DIR/.in-progress.sql.gz"
docker compose -f "$FILE" exec -T db pg_dump -U predictor ucl_predictor | gzip > "$tmp"

# Пустой или обрезанный дамп — это не копия, а ложное спокойствие
size=$(wc -c < "$tmp")
if [ "$size" -lt 1000 ]; then
    rm -f "$tmp"
    echo "Копия не сделана: база ответила пустым дампом ($size байт)." >&2
    echo "Проверьте, работает ли контейнер db:  docker compose -f $FILE ps" >&2
    exit 1
fi

mv "$tmp" "$name"
cp "$name" "$DIR/latest.sql.gz"

# Храним только последние KEEP копий, остальные удаляем
ls -1t "$DIR"/ucl-*.sql.gz 2>/dev/null | tail -n +$((KEEP + 1)) | xargs -r rm --

count=$(ls -1 "$DIR"/ucl-*.sql.gz 2>/dev/null | wc -l)
echo "Копия сохранена: $name ($(du -h "$name" | cut -f1)), всего копий: $count"

copy_aside "$name"
