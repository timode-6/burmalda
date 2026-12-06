# бурмалда

Personal AI assistant — Module 1. The Docker executor, LiteLLM client, PostgreSQL session service, CLI, owner-only Telegram adapter, persistent task queue, reminders, observability and calendar integrations are implemented.

## Local development

Use JDK 21, the included Gradle wrapper and Docker with Linux containers. On Windows use `gradlew.bat`.

Start Ollama separately and install `qwen2.5:7b`. Copy `.env.example` to `.env` and set `BURMALDA_DB_PASSWORD`. Copy `infra/gateway.env.example` to `infra/gateway.env` and fill `LITELLM_MASTER_KEY`, `LITELLM_SALT_KEY` and `POSTGRES_PASSWORD` with your own random values. Use an `sk-` prefix for the master key and URL-safe characters for the infrastructure database password. Keep the salt key stable. Cloud provider keys can remain empty.

If Docker is not on PATH, set `BURMALDA_DOCKER_EXECUTABLE` to its full path. The `run` task builds the sandbox image and starts PostgreSQL, LiteLLM and Jaeger using `infra/compose.yml` before Java. The gateway is available at http://127.0.0.1:4000; Admin UI is at `/ui` (user `admin`, password: master key). Containers remain running after Java exits.

```sh
./gradlew clean build
./gradlew --console=plain run
```

Set `BURMALDA_DB_PASSWORD` and an application virtual key in `BURMALDA_GATEWAY_KEY` in the root `.env` once. Java reads this file automatically; existing process environment variables override its values. Run `./gradlew --console=plain run` for an interactive chat, or add `--args=workspace-read` / `--args=workspace` to enable read-only / read-write workspace tools. Commands: `/help`, `/session`, `/exit`; end-of-input also exits. Empty lines are skipped, and a failed request does not close the CLI. All modes resume the same PostgreSQL session.

Generate the application virtual key in the local LiteLLM Admin UI, limiting its models to `main`, `fast` and `embed`, then save the generated key in `.env`. This is a separate key from `LITELLM_MASTER_KEY`; the master key stays in `infra/gateway.env`. See [LiteLLM key management](https://docs.litellm.ai/docs/proxy/virtual_keys).

Console input/output and the application JVM use UTF-8. In IntelliJ IDEA, set **Settings → Editor → General → Console → Default Encoding → UTF-8** if Russian text is garbled, then restart the Gradle run. This console setting is separate from the source file encoding.

A prompt passed as an argument, such as `--args="Hello"` or `--args="workspace-read List files"`, still runs one turn and exits. In this single-turn mode, `BURMALDA_TRACE_TOOLS=true` enables tool diagnostics.

SET-01 contracts live in `dev.burmalda.contract`. The offline tool-call example runs as part of the test suite. See `docs/decisions.md` for ownership and integration behavior.

`test` runs offline checks by default. To include Docker tests with a running engine and prebuilt sandbox image, set `$env:BURMALDA_DOCKER_TESTS = "true"` in PowerShell, then run `./gradlew.bat test`. Remove the variable afterwards with `Remove-Item Env:BURMALDA_DOCKER_TESTS`.

Set `BURMALDA_DB_TESTS=true` and the database connection variables to include the PostgreSQL integration test in the same `test` task. It uses a fake model and a temporary schema, leaving the owner's conversation untouched.

## Telegram

Create a bot with [@BotFather](https://t.me/BotFather) using `/newbot`. Set its display name to **бурмалда**, choose an available username ending in `bot`, and save the token in the root `.env` as `TELEGRAM_BOT_TOKEN`. Open your new bot and send `/start`.

Before starting the application, run this in PowerShell from the project root to find your numeric user ID. It prints only IDs and usernames, not the token or message text. Choose your own account, then save its ID as `TELEGRAM_OWNER_ID` in `.env` (not an `@username`). If the list is empty, send another message to your bot and repeat.

```powershell
try {
    $tokenLine = Get-Content .env | Where-Object { $_ -match '^TELEGRAM_BOT_TOKEN=' } | Select-Object -Last 1
    $botToken = ($tokenLine -split '=', 2)[1].Trim().Trim('"')
    $updates = Invoke-RestMethod -Method Post -Uri ("https://api.telegram.org/bot{0}/getUpdates" -f $botToken) -Body @{ timeout = 0 } -ErrorAction Stop
    $updates.result | Where-Object { $_.message.chat.type -eq 'private' } |
        Select-Object @{Name='ID'; Expression={$_.message.from.id}}, @{Name='Username'; Expression={$_.message.from.username}} -Unique
} catch {
    Write-Host 'Could not read updates. Check the token and stop any other instance of this bot.'
} finally {
    Remove-Variable tokenLine, botToken, updates -ErrorAction SilentlyContinue
}
```

Run the usual `./gradlew --console=plain run`. Telegram polls in the background while CLI uses the same service, active session, history and queue. `workspace` / `workspace-read` apply the same tool permissions to both channels. The bot accepts only the configured owner's private messages; other users and groups are ignored before enqueueing. `/start`, `/help` and `/session` are local commands. Replies contain the project name; long answers are split into plain-text messages. Only text input is supported.

Leave both Telegram settings empty to use CLI alone; partially configured settings fail at startup. `/exit` or CLI end-of-input stops the bot as well. Single-turn command-line prompts do not start Telegram. Use only one running instance for each bot token; an existing webhook must be removed before polling can work. Temporary connection errors and rate limits are retried without rerunning the agent turn; permanent API errors stop Telegram and leave CLI available.

`PostgresTelegramStore` commits the update receipt, queued task and polling checkpoint together. `(bot_id, update_id)` prevents duplicate tasks. Local command replies are persisted too. `telegram_deliveries` is the shared outbound queue for conversation replies and reminders. Polling and delivery have independent threads: delivery reads saved results and checkpoints successful message parts. On restart, ready answers resume automatically; they remain scoped to the original bot and owner. Abandoned executions produce an interruption notice rather than running tools again. Idle polling checkpoints expire before Telegram can randomize update numbering after a quiet week.

Telegram delivery uses retries. If Telegram accepts a part but its acknowledgement or the database checkpoint is lost, the last part can be sent again; this does not execute the agent again. Confirmed parts are skipped on restart. The application cannot commit a Telegram send and a PostgreSQL update as one atomic transaction.

Offline tests use a local fake Telegram API and fake models. A real Telegram demo still requires your local token and owner ID. API behavior follows the [Telegram Bot API](https://core.telegram.org/bots/api#getupdates).

## Persistent conversation queue

Each accepted message is committed to PostgreSQL `tasks` before execution. `PostgresTaskStore` handles SQL and atomic history/result persistence; `TaskWorker` executes one turn at a time; `DefaultSessionService` retains the existing channel contract. The task status enum is `PENDING`, `RUNNING`, `SUCCEEDED`, `FAILED`, `INTERRUPTED`. A PostgreSQL advisory lock rejects a second worker for the same session; it does not hold a transaction open during model/tool calls.

On startup, pending tasks resume in order; completed and failed tasks are not executed again. An abandoned `RUNNING` task becomes `INTERRUPTED`, because external tool effects may already have occurred. Normal shutdown finishes the active turn and leaves unclaimed work for the next startup. `BURMALDA_QUEUE_POLL_MS` controls task and Telegram delivery polling; CLI submissions also wake the task worker immediately.

If the worker's database connection fails, it reconnects with a retry delay and reacquires the session lock. Pending tasks and their waiting CLI callers continue after recovery. Tasks left `RUNNING`, including a claim whose acknowledgement was lost, become `INTERRUPTED` and are never automatically replayed. Affected live callers receive an error; Telegram receives the stored interruption notice. If completion committed before its acknowledgement was lost, its saved answer remains authoritative. Shutdown also stops reconnect retries.

Live CLI callers retain process-local response futures; recovered CLI results are available in conversation history. Telegram receives saved results through its persistent delivery records. Run `test` with `BURMALDA_DB_TESTS=true` to verify PostgreSQL recovery, deduplication, delivery progress, reminder scheduling and transaction rollback in isolated schemas; connection settings are read from `.env` or the environment.

## Reminders

With Telegram configured, start the usual `run` and ask in CLI or Telegram: `Напомни через две минуты проверить духовку`, `Напоминай каждый день в 19:00 позвонить`, `Покажи мои напоминания` or `Отмени напоминание ...`. The model uses `current_time`, `create_reminder`, `list_reminders` and `cancel_reminder`; tool descriptions and schemas live in `src/main/resources/reminder/tools.json`. These tools are available in every chat mode. Workspace file operations retain their existing permissions and Docker execution.

`BURMALDA_TIMEZONE` defaults to `Europe/Minsk`. Creation takes a future local ISO date-time and `ONCE`, `DAILY` or `WEEKLY`; an initially ambiguous or nonexistent clock-change time must be clarified. Repeats retain local clock time: future DST gaps shift forward and overlaps use the earlier offset. After downtime, one overdue notification is queued, then a recurring schedule advances to its next future occurrence. A reminder's original timezone is stored with its schedule.

`Reminder` contains data and schedule calculations; `ReminderService` handles owner operations and checks due reminders with a single-thread scheduled executor; `ReminderStore` defines persistence; `PostgresReminderStore` commits schedule changes and outgoing notifications together; `ReminderTools` validates model arguments and delegates shell/file calls to the sandbox. Telegram retry/poll waits use a shutdown signal with a timeout, allowing close to wake them immediately. The engine accepts the general `ToolExecutor`; `SandboxExecutor` extends it for isolated execution. Delivery itself never calls the model. The configured bot and owner are fixed by application settings and cannot be supplied by a tool call.

Cancellation stops future occurrences and pending notifications, including retries waiting on Telegram. A notification already being sent may still arrive. Keep the application running for timely delivery; saved overdue reminders resume after startup. Lists show up to 20 active reminders for the current session. Ordinary startup applies the reminder/outbound queue schema and migrates older delivery checkpoints without resetting them.

## Calendars

Google Calendar supports reading and creating events in an owned calendar. The external ICS calendar is read-only; the example configuration uses the public [F1 qualifying/race feed](https://f1calendar.com/). Leave `EXTERNAL_CALENDAR_URL` empty to disable it, or set your own HTTP(S) ICS subscription URL. Subscription URLs stay in configuration, not model arguments.

To connect Google Calendar:

1. In [Google Cloud Console](https://console.cloud.google.com/), enable **Google Calendar API**, configure the OAuth consent screen and add your Google account as a test user if the app is in testing mode.
2. Create an OAuth client of type **Desktop app**. Save its downloaded JSON as `secrets/google-calendar-client.json` inside the project. This directory is ignored by Git.
3. Set `PERSONAL_CALENDAR_CREDENTIALS_FILE=./secrets/google-calendar-client.json` in `.env`. Keep `PERSONAL_CALENDAR_ID=primary` and the default token file unless you need another calendar you own.
4. Run `./gradlew --console=plain run --args=calendar-auth`, open the printed Google authorization link and approve access. The local callback saves a refresh token in `PERSONAL_CALENDAR_TOKEN_FILE`; no authorization code or token enters the chat. Repeat this setup if Google revokes or expires access.
5. Start the usual `run`. Ask `Что у меня в календаре на этой неделе?`, `Когда ближайшие гонки F1?` or `Создай встречу завтра с 18:00 до 19:00, тренировка`. Google setup is optional; the external calendar works independently.

`calendar_propose_event` only saves a draft. The application displays its title, dates, timezone and location, then waits up to ten minutes for an exact `да` or `нет` from the owner. This works across CLI and Telegram and survives restart. Other input cancels the draft and continues the conversation. Only one draft is pending per session; confirmations are intended for a sequential dialogue, not batches of pre-sent yes/no messages. Approval requires a successfully committed question task and rejects inputs timestamped before that task's completion marker; this is not proof of message delivery. Model/tool text cannot approve writes. `workspace-read` disables calendar proposals and confirmations.

If the write result is uncertain, another `да` checks/retries the same Google event ID rather than generating a new ID. Cancelling an uncertain attempt cannot delete an event Google may already have accepted. Running tasks are never automatically replayed after a crash. Updating/deleting events and inviting attendees are outside this implementation.

Calendar tools use `BURMALDA_TIMEZONE` (default `Europe/Minsk`); ambiguous/nonexistent local times require an explicit offset. All-day end dates are exclusive. Reads cover at most 93 days and return up to 20 events with a bounded JSON result and a `truncated` flag. ICS handles recurrence rules, exclusions, moved instances and cancelled events; second/minute recurrences and overly dense expansions are rejected. Calendar content cannot supply credentials, endpoints or additional timezone-download URLs.

Ordinary startup adds the `calendar_drafts` table without resetting existing data. The context default and Ollama `main`/`fast` routes now use **16384 tokens** to fit the combined tool schemas and calendar results. Update an older explicit `BURMALDA_CONTEXT_TOKENS=4096` in `.env` to `16384`; for another model, keep the application budget within its actual configured context window. Calendar tests use fake Google/OAuth/ICS servers; a live Google demonstration requires your own authorization.

## Observability

Start the application with the usual `run` command, then open [Jaeger](http://127.0.0.1:16686) and select service `burmalda`. A conversation trace shows acceptance, task execution, model/tool calls and history commit; queue waiting time is the task's `queue_wait_ms` attribute. Telegram delivery continues the saved trace. Local CLI commands also produce traces without calling a model. Search by trace ID or the `task_id` tag to inspect one task. Reminder preparation starts a separate trace linked to its creation; delivery continues that occurrence's trace.

Technical events are written as UTF-8 JSON Lines to `logs/burmalda-YYYY-MM-DD.jsonl` (UTC dates). Events include IDs, channel, operation outcome, duration, error class and model token counts. `trace_id` connects a log entry to Jaeger. Only allowed technical fields are recorded: messages, prompts, tool arguments/results, credentials and exception messages are excluded. Existing opt-in `BURMALDA_TRACE_TOOLS` console diagnostics still print tool payloads and are separate from these logs.

`EventLog` writes filtered events; `Telemetry` owns OpenTelemetry configuration and operation scopes. `ObservedModelGateway` and `ObservedToolExecutor` wrap the existing contracts to measure calls without changing the engine. W3C `traceparent` is stored with tasks, reminders and outgoing deliveries so correlation survives worker threads and application restarts. Completed spans are exported asynchronously; an unavailable log directory or trace collector does not prevent replies. Abrupt termination can lose spans not yet exported.

Settings live in `.env.example`: `OTEL_EXPORTER_OTLP_ENDPOINT` defaults to `http://127.0.0.1:4318` (HTTP OTLP), `OTEL_SERVICE_NAME` to `burmalda`, `BURMALDA_LOG_DIR` to `./logs` and `BURMALDA_LOG_LEVEL` to `INFO` (`INFO`, `WARN`, `ERROR`, `OFF`). Set `OTEL_SDK_DISABLED=true` to disable trace export while keeping JSON logs. Jaeger stores traces for 72 hours in the Docker `trace-data` volume, preserving them across container recreation. Both Jaeger ports are published only on localhost.

The [LiteLLM Admin UI](http://127.0.0.1:4000/ui) remains the spend dashboard: inspect usage, costs and the existing 20 USD/month budget there. Token counts also appear on model spans; monetary accounting stays in the gateway. Local Ollama requests can have zero monetary cost. Admin credentials remain in `infra/gateway.env` and are never passed to the Java agent or tools.

## Configuration

`.env.example` contains sandbox and application settings. `ApplicationEnvironment` loads `.env` from the working directory (the project root for Gradle `run`), with process environment variables taking precedence. A missing file is allowed when settings are supplied entirely through the environment. `infra/gateway.env` belongs to Compose and LiteLLM only and is never loaded by Java. Never commit secrets or pass provider/admin keys to the Java agent or sandbox; the application needs a separate virtual gateway key.

PostgreSQL also hosts the application's `burmalda` database. The one-shot `app-db-init` service creates it, its separate non-admin `burmalda` role and the `sessions`/`messages`/`tasks` tables using `infra/create-app-db.sql`. One session is active for the configured owner; messages have a per-session position, kind and complete JSON payload. Repeated startup preserves data and applies the password from `.env`. Java connects at `jdbc:postgresql://127.0.0.1:5432/burmalda`; the port is published only on localhost. A completed turn, task status and reply are committed in one transaction before the live caller receives its answer.

Models are configured in `infra/litellm.yml`: `main` and `fast` currently share `qwen2.5:7b`. `OLLAMA_API_BASE` in the gateway environment points to the external Ollama; `host.docker.internal` refers to the host from inside Docker. Ollama must listen on an address reachable from the containers. Sandbox limits are listed in `.env.example`; only the session folder is mounted at `/workspace`.

The gateway budget is 20 USD per calendar month (`max_budget: 20`, `budget_duration: 1mo`). Zero-priced local Ollama calls do not consume this monetary allowance.

## Status

PLAT-01: isolated Bash/PowerShell execution, gateway authentication, native tool calling and monthly budget are verified. ENG-02 workspace tools are connected through the PLAT-02 PostgreSQL session service. PLAT-03 includes the durable queue with database reconnection, reminders, JSON logs and Jaeger tracing. PLAT-04 implements Google Calendar read/create with owner approval and an external read-only ICS calendar; live Google authorization/demo remains pending. Latest `build` after ENG-05 integration: 142 tests passed, 13 skipped with PostgreSQL checks enabled and Docker tests disabled; real Java trace export and storage after Jaeger recreation were verified earlier. CLI and Telegram are implemented; a live owner demo is separate from the automated fake-model/API checks. The `embed` route supports persistent owner memory. See `docs/backlog.md` and `docs/rubric-evidence.md`.

## Persistent owner memory

Pull the embedding model on the Ollama instance used by LiteLLM. For the standalone
Docker container used in the demo, run `docker exec burmalda-ollama ollama pull nomic-embed-text`.
The application virtual key needs access to both `main` and `embed`. A key issued
only for `main` must be updated or replaced. Apply the Compose and database
initialization changes with `./gradlew infraUp` before using memory. The database
uses PostgreSQL 17 with pgvector and the existing gateway database volume.

In CLI or Telegram, ask to remember a fact, recall it using a related query,
then forget it by its returned UUID. Recall ranks up to three saved facts by
cosine distance. Both channels use the single owner's memory across sessions.
The application writes and deletes memories in response to explicit requests.
Workspace-read mode advertises recall only among the memory tools. Forgetting a
fact deletes its vector-store entry; conversation transcripts have their own lifecycle.

Run `./gradlew test --tests '*MemoryToolsTest'` for offline checks. After infraUp,
run `BURMALDA_DB_TESTS=true ./gradlew test --tests '*PostgresMemoryTest'` to
exercise real pgvector search, cross-session recall, duplicate saves and deletion
with a local fake embedding endpoint.

## GitHub MCP read (ENG-05)

Set `BURMALDA_GITHUB_REPO=timode-6/burmalda` (or your own owner/repo) and
`GITHUB_MCP_TOKEN` in the root .env. Use a fine-grained GitHub token restricted to
the selected repository with Contents read access. Pull the official local server
once with `docker pull ghcr.io/github/github-mcp-server`. The app uses the local image,
passes the token by environment to that server only among its containers, and
advertises one native tool when both settings are filled.

For the defense, run
`BURMALDA_TRACE_TOOLS=true ./gradlew --console=plain run -x infraUp --args="Use github_latest_commit to report the current default branch commit SHA and link"`
after starting the infrastructure. Compare the tool result to the default branch
on GitHub. The Java client starts the server over stdio, negotiates the protocol,
pages through tools/list, and invokes list_commits with perPage=1. The repository
comes from owner configuration. Only the SHA and commit URL return to the model.
Offline protocol tests use a separate fixture JVM and need no credentials.

## Web search (ENG-06)

Set `SEARCH_API_KEY` to a Tavily API key in the application
environment or root .env. CLI and Telegram then advertise `web_search`. The app
sends the query to Tavily over HTTPS and returns up to three titles, source URLs
and snippets as untrusted data. The provider body is limited to 256 KiB and the
serialized tool result to 1,536 UTF-8 bytes. The tool does not open result URLs.

With infrastructure running, use
`BURMALDA_TRACE_TOOLS=true ./gradlew --console=plain run -x infraUp --args="Use web_search to find the official pgvector documentation and give its source URL"`.
Verify the tool result contains a title, URL and snippet. Offline HTTP tests run
as part of the regular Gradle test task.
