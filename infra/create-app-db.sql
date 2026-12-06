\getenv app_password BURMALDA_DB_PASSWORD

SELECT 'CREATE ROLE burmalda LOGIN'
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'burmalda')
\gexec

-- Apply the configured password on repeated starts without replacing stored data.
SELECT format(
    'ALTER ROLE burmalda LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L',
    :'app_password'
)
\gexec

SELECT 'CREATE DATABASE burmalda OWNER burmalda'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'burmalda')
\gexec

REVOKE ALL ON DATABASE burmalda FROM PUBLIC;

\connect burmalda
CREATE SCHEMA IF NOT EXISTS memory_ext;
CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA memory_ext;
GRANT USAGE ON SCHEMA memory_ext TO burmalda;
SET ROLE burmalda;

BEGIN;

CREATE TABLE IF NOT EXISTS public.sessions (
    id UUID PRIMARY KEY,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- One configured owner shares one active conversation across CLI and Telegram.
CREATE UNIQUE INDEX IF NOT EXISTS sessions_one_active
    ON public.sessions (is_active) WHERE is_active;

CREATE TABLE IF NOT EXISTS public.messages (
    session_id UUID NOT NULL REFERENCES public.sessions (id) ON DELETE CASCADE,
    position INTEGER NOT NULL CHECK (position >= 0),
    kind TEXT NOT NULL CHECK (kind IN ('user', 'assistant', 'tool')),
    payload JSON NOT NULL CHECK (json_typeof(payload) = 'object'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (session_id, position)
);

CREATE TABLE IF NOT EXISTS public.tasks (
    id UUID PRIMARY KEY,
    position BIGINT GENERATED ALWAYS AS IDENTITY UNIQUE,
    session_id UUID NOT NULL REFERENCES public.sessions (id) ON DELETE CASCADE,
    channel TEXT NOT NULL CHECK (channel IN ('CLI', 'TELEGRAM')),
    message JSON NOT NULL CHECK (json_typeof(message) = 'object'),
    status TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'INTERRUPTED')),
    result JSON CHECK (json_typeof(result) = 'string'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMPTZ,
    CHECK ((status = 'SUCCEEDED') = (result IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS tasks_pending_order
    ON public.tasks (session_id, position) WHERE status = 'PENDING';

ALTER TABLE public.tasks ADD COLUMN IF NOT EXISTS trace_parent TEXT NOT NULL DEFAULT '';

CREATE TABLE IF NOT EXISTS public.telegram_offsets (
    bot_id BIGINT PRIMARY KEY CHECK (bot_id > 0),
    next_offset BIGINT NOT NULL CHECK (next_offset >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Receipt, queued work and checkpoint are committed together before acknowledging an update.
CREATE TABLE IF NOT EXISTS public.reminders (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL REFERENCES public.sessions (id),
    bot_id BIGINT NOT NULL CHECK (bot_id > 0),
    owner_id BIGINT NOT NULL CHECK (owner_id > 0),
    text TEXT NOT NULL CHECK (char_length(text) BETWEEN 1 AND 2000),
    starts_at TIMESTAMP NOT NULL,
    zone_id TEXT NOT NULL,
    recurrence TEXT NOT NULL CHECK (recurrence IN ('ONCE', 'DAILY', 'WEEKLY')),
    next_run_at TIMESTAMPTZ NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'CANCELLED', 'COMPLETED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS reminders_due
    ON public.reminders (bot_id, owner_id, next_run_at) WHERE status = 'ACTIVE';

ALTER TABLE public.reminders ADD COLUMN IF NOT EXISTS trace_parent TEXT NOT NULL DEFAULT '';

CREATE TABLE IF NOT EXISTS public.telegram_deliveries (
    id UUID PRIMARY KEY,
    position BIGINT GENERATED ALWAYS AS IDENTITY UNIQUE,
    bot_id BIGINT NOT NULL CHECK (bot_id > 0),
    owner_id BIGINT NOT NULL CHECK (owner_id > 0),
    task_id UUID UNIQUE REFERENCES public.tasks (id) DEFERRABLE INITIALLY DEFERRED,
    reply JSON CHECK (json_typeof(reply) = 'string'),
    reminder_id UUID REFERENCES public.reminders (id),
    occurrence_at TIMESTAMPTZ,
    sent_chars INTEGER NOT NULL DEFAULT 0 CHECK (sent_chars >= 0),
    delivered_at TIMESTAMPTZ,
    cancelled BOOLEAN NOT NULL DEFAULT FALSE,
    CHECK ((task_id IS NULL) <> (reply IS NULL)),
    CHECK ((reminder_id IS NULL) = (occurrence_at IS NULL)),
    CHECK (reminder_id IS NULL OR task_id IS NULL),
    UNIQUE (reminder_id, occurrence_at)
);

CREATE INDEX IF NOT EXISTS telegram_ready_delivery
    ON public.telegram_deliveries (bot_id, owner_id, position) WHERE delivered_at IS NULL AND NOT cancelled;

ALTER TABLE public.telegram_deliveries ADD COLUMN IF NOT EXISTS trace_parent TEXT NOT NULL DEFAULT '';

CREATE TABLE IF NOT EXISTS public.telegram_updates (
    bot_id BIGINT NOT NULL CHECK (bot_id > 0),
    update_id BIGINT NOT NULL CHECK (update_id >= 0),
    owner_id BIGINT NOT NULL CHECK (owner_id > 0),
    task_id UUID UNIQUE REFERENCES public.tasks (id) DEFERRABLE INITIALLY DEFERRED,
    reply JSON CHECK (json_typeof(reply) = 'string'),
    sent_chars INTEGER NOT NULL DEFAULT 0 CHECK (sent_chars >= 0),
    delivered_at TIMESTAMPTZ,
    PRIMARY KEY (bot_id, update_id),
    CHECK ((task_id IS NULL) <> (reply IS NULL))
);

CREATE INDEX IF NOT EXISTS telegram_pending_delivery
    ON public.telegram_updates (bot_id, owner_id, update_id) WHERE delivered_at IS NULL;

-- Preserve delivery progress from the earlier combined receipt/delivery table.
ALTER TABLE public.telegram_updates ADD COLUMN IF NOT EXISTS delivery_id UUID NOT NULL DEFAULT gen_random_uuid();
CREATE UNIQUE INDEX IF NOT EXISTS telegram_update_delivery ON public.telegram_updates (delivery_id);
INSERT INTO public.telegram_deliveries (id, bot_id, owner_id, task_id, reply, sent_chars, delivered_at)
    SELECT delivery_id, bot_id, owner_id, task_id, reply, sent_chars, delivered_at
    FROM public.telegram_updates ON CONFLICT (id) DO NOTHING;

-- One owner per deployment. Memory outlives individual conversations.
CREATE TABLE IF NOT EXISTS public.memories (
    id UUID PRIMARY KEY,
    fact TEXT NOT NULL CHECK (length(fact) BETWEEN 1 AND 512),
    model TEXT NOT NULL,
    embedding memory_ext.vector NOT NULL,
    UNIQUE (model, fact)
);

CREATE TABLE IF NOT EXISTS public.calendar_drafts (
    session_id UUID PRIMARY KEY REFERENCES public.sessions (id),
    id UUID NOT NULL UNIQUE,
    title TEXT NOT NULL CHECK (length(title) BETWEEN 1 AND 200),
    starts_at TEXT NOT NULL,
    ends_at TEXT NOT NULL,
    all_day BOOLEAN NOT NULL,
    location TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    state TEXT NOT NULL CHECK (state IN ('DRAFT','WAITING','APPLYING','APPLIED')),
    origin_task_id UUID REFERENCES public.tasks (id)
);

COMMIT;
RESET ROLE;
