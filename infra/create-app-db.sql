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

COMMIT;
RESET ROLE;
