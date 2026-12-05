# Module 1 rubric evidence
Update status, test and demo links as each feature merges. PLAT-01 verified on 2026-12-05: 79 tests passed, two POSIX checks skipped on Windows with Docker Desktop. Other stages remain pending.

PLAT-02 offline verification on 2026-12-05: 84 tests passed, 14 skipped with Docker/database checks disabled and platform conditions applied. Eight Telegram tests cover owner authentication, configuration, commands, Unicode splitting, model errors, rate limits, permanent API errors, shared CLI history and shutdown. Live Telegram demonstration remains pending owner setup.

PLAT-03 queue, Telegram recovery and reminders verified on 2026-12-06: `clean build infraUp` passed with `BURMALDA_DB_TESTS=true` and Docker tests disabled (108 passed, 13 skipped). [Queue tests](../src/test/java/dev/burmalda/session/PostgresTaskStoreTest.java) cover atomic completion, recovery and deduplication. [Reminder persistence tests](../src/test/java/dev/burmalda/session/PostgresReminderStoreTest.java) cover overdue delivery, missed-repeat coalescing, cancellation/rollback and migration preserving existing delivery progress. [Schedule tests](../src/test/java/dev/burmalda/reminder/ReminderTest.java) cover daily/weekly times and DST; [native tool tests](../src/test/java/dev/burmalda/reminder/ReminderToolsTest.java) use a fake model and fixed clock. [Telegram tests](../src/test/java/dev/burmalda/channel/TelegramChannelTest.java) include cancellation during retry. No real Telegram messages or live model requests were used. Observability remains pending.

| Criterion | Points | Issue | Evidence |
|---|---:|---|---|
| Filesystem, AGENTS.md, SKILL.md, directory tree | 5 | ENG-02 | [Workspace tests](../src/test/python/test_workspace_tools.py) passed for scoped instructions, lazy skill loading, file edits, and path restrictions. [Docker integration test](../src/test/java/dev/burmalda/workspace/WorkspaceDockerTest.java) passed. In the live demo, the agent created `marker-731.txt`, then a fresh read-only run listed it and read `buongiorno`. |
| Gateway client and native tool calling | 5 | ENG-01 | Pending |
| MCP | 5 | ENG-05 | Pending |
| Shell/OS, Linux and PowerShell 7+ | 5 | PLAT-01 | [Docker tests](../src/test/java/dev/burmalda/sandbox/DockerSandboxIntegrationTest.java): Bash and PowerShell 7 in Linux containers; native Windows/macOS scope remains open |
| User interface | 5 | PLAT-02 | [CLI](../src/main/java/dev/burmalda/channel/CliChannel.java) and [Telegram](../src/main/java/dev/burmalda/channel/TelegramChannel.java): shared SessionService, project name, local commands and error handling; [CLI tests](../src/test/java/dev/burmalda/channel/CliChannelTest.java) and [Telegram fake-API tests](../src/test/java/dev/burmalda/channel/TelegramChannelTest.java). Live Telegram demo pending local setup. |
| Context and compaction | 5 | ENG-03 | Pending |
| Gateway budgets, routing, logs | 4 | PLAT-01 | [LiteLLM config](../infra/litellm.yml): main/fast routing, authentication and tool-call round trip verified; three calls / 479 tokens persisted in DB; 20 USD/month budget and reset time confirmed through API |
| Short and long-term vector memory | 4 | ENG-04, PLAT-02 | Pending |
| Shared channels and queue | 4 | PLAT-02, PLAT-03 | [Session service tests](../src/test/java/dev/burmalda/session/DefaultSessionServiceTest.java), [history tests](../src/test/java/dev/burmalda/session/PostgresSessionStoreTest.java) and [queue tests](../src/test/java/dev/burmalda/session/PostgresTaskStoreTest.java): serialization, recovery, atomic completion and Telegram deduplication verified. Both channels share execution; [fake-API tests](../src/test/java/dev/burmalda/channel/TelegramChannelTest.java) cover restart delivery. [Reminders](../src/test/java/dev/burmalda/session/PostgresReminderStoreTest.java) use the same persistent outbound queue. |
| Sandbox | 4 | PLAT-01 | [DockerSandboxIntegrationTest](../src/test/java/dev/burmalda/sandbox/DockerSandboxIntegrationTest.java): all 16 cases passed on Windows with Docker Desktop |
| Observability | 4 | PLAT-03 | Pending |
| Search | 1 | ENG-06 | Pending |
| Reminders | 1 | PLAT-03 | Once/daily/weekly create/list/cancel tools, fixed owner destination, stored timezone and overdue recovery. [Native tool tests](../src/test/java/dev/burmalda/reminder/ReminderToolsTest.java), [calendar calculations](../src/test/java/dev/burmalda/reminder/ReminderTest.java) and [PostgreSQL delivery tests](../src/test/java/dev/burmalda/session/PostgresReminderStoreTest.java) passed. Live owner demo remains optional/pending. |
| Personal calendar | 1 | PLAT-04 | Pending |
| External calendar | 1 | PLAT-04 | Pending |
| GitHub | 1 | ENG-05 | Pending |
| Optional extras | Up to 5 | Deferred | Pending |
