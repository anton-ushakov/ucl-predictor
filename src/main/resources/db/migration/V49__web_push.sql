-- Оповещения для веб-версии (iPhone и браузеры): подписки браузеров и ключ сервера.
-- Ключ создаётся сам при первой подписке и хранится здесь же: настраивать ничего не нужно.
-- Если его стереть, все браузеры придётся подписать заново.
CREATE TABLE web_push_keys (
    id          SMALLINT    PRIMARY KEY,
    public_key  TEXT        NOT NULL,
    private_key TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL
);

CREATE TABLE web_push_subscriptions (
    id         BIGSERIAL   PRIMARY KEY,
    user_id    BIGINT      NOT NULL REFERENCES app_users (id) ON DELETE CASCADE,
    endpoint   TEXT        NOT NULL UNIQUE,
    p256dh     TEXT        NOT NULL,
    auth       TEXT        NOT NULL,
    -- адрес сайта, с которого подписались: им сервер подписывается перед Apple и Google
    origin     TEXT,
    created_at TIMESTAMPTZ NOT NULL,
    seen_at    TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_web_push_subscriptions_user ON web_push_subscriptions (user_id);
