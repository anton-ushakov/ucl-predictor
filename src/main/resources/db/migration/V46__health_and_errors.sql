-- Сторож свежести данных.
--
-- Сервер живёт на домашнем ноутбуке, и самая неприятная поломка — не та, при которой он
-- падает (это видно сразу), а та, при которой он тихо перестаёт обновлять матчи: кончился
-- лимит запросов к источнику, источник ответил пустотой, задача споткнулась. Снаружи всё
-- выглядит работающим, просто счёт вчерашний. Поэтому записываем, когда обновление
-- последний раз прошло успешно, и сравниваем с текущим временем.
CREATE TABLE feed_health (
    name       TEXT        PRIMARY KEY,
    last_ok_at TIMESTAMPTZ NOT NULL
);

-- Падения приложения на телефонах.
--
-- Когда у друга «приложение закрылось», узнать причину было неоткуда: логов на его телефоне
-- никто не читает, а пересказать стектрейс человек не может. Теперь приложение сохраняет
-- падение у себя и при следующем запуске отправляет сюда.
CREATE TABLE app_errors (
    id            BIGSERIAL   PRIMARY KEY,
    user_id       BIGINT      REFERENCES app_users (id) ON DELETE SET NULL,
    version_code  INTEGER,
    version_name  TEXT,
    android       TEXT,
    device        TEXT,
    message       TEXT        NOT NULL,
    stack         TEXT        NOT NULL,
    happened_at   TIMESTAMPTZ NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_app_errors_created ON app_errors (created_at DESC);
