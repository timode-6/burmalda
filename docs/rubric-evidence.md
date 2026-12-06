# Module 1 rubric evidence
Update status, test and demo links as each feature merges. PLAT-01 verified on 2026-12-05: 79 tests passed, two POSIX checks skipped on Windows with Docker Desktop. Other stages remain pending.

PLAT-02 offline verification on 2026-12-05: 84 tests passed, 14 skipped with Docker/database checks disabled and platform conditions applied. Eight Telegram tests cover owner authentication, configuration, commands, Unicode splitting, model errors, rate limits, permanent API errors, shared CLI history and shutdown. Live Telegram demonstration remains pending owner setup.

| Criterion | Points | Issue | Evidence |
|---|---:|---|---|
| Filesystem, AGENTS.md, SKILL.md, directory tree | 5 | ENG-02 | [Workspace tests](../src/test/python/test_workspace_tools.py) passed for scoped instructions, lazy skill loading, file edits, and path restrictions. [Docker integration test](../src/test/java/dev/burmalda/workspace/WorkspaceDockerTest.java) passed. In the live demo, the agent created `marker-731.txt`, then a fresh read-only run listed it and read `buongiorno`. |
| Gateway client and native tool calling | 5 | ENG-01 | [EngineTest](../src/test/java/dev/burmalda/engine/EngineTest.java) verifies native tool definitions and matching `tool_call_id` values in follow-up requests. In the live LiteLLM/Ollama demo, the agent called `edit_file` to save `marker-731.txt`. A fresh read-only run called `list_files` and `read_file` and returned `buongiorno`. |
| MCP | 5 | ENG-05 | Pending |
| Shell/OS, Linux and PowerShell 7+ | 5 | PLAT-01 | [Docker tests](../src/test/java/dev/burmalda/sandbox/DockerSandboxIntegrationTest.java): Bash and PowerShell 7 in Linux containers; native Windows/macOS scope remains open |
| User interface | 5 | PLAT-02 | [CLI](../src/main/java/dev/burmalda/channel/CliChannel.java) and [Telegram](../src/main/java/dev/burmalda/channel/TelegramChannel.java): shared SessionService, project name, local commands and error handling; [CLI tests](../src/test/java/dev/burmalda/channel/CliChannelTest.java) and [Telegram fake-API tests](../src/test/java/dev/burmalda/channel/TelegramChannelTest.java). Live Telegram demo pending local setup. |
| Context and compaction | 5 | ENG-03 | [ContextWindowTest](../src/test/java/dev/burmalda/engine/ContextWindowTest.java) verifies that long histories are summarized within budget and tool calls stay paired with their results. [SessionCompactionTest](../src/test/java/dev/burmalda/engine/SessionCompactionTest.java) verifies that the full transcript survives compaction across simulated Telegram and CLI turns using a fake gateway and an in-memory store. |
| Gateway budgets, routing, logs | 4 | PLAT-01 | [LiteLLM config](../infra/litellm.yml): main/fast routing, authentication and tool-call round trip verified; three calls / 479 tokens persisted in DB; 20 USD/month budget and reset time confirmed through API |
| Short and long-term vector memory | 4 | ENG-04, PLAT-02 | Pending |
| Shared channels and queue | 4 | PLAT-02, PLAT-03 | [Session service tests](../src/test/java/dev/burmalda/session/DefaultSessionServiceTest.java) and [PostgreSQL test](../src/test/java/dev/burmalda/session/PostgresSessionStoreTest.java): serialization, restart persistence and rollback verified. Both adapters share one instance; [fake-API integration test](../src/test/java/dev/burmalda/channel/TelegramChannelTest.java) exercises Telegram → CLI history. Live Telegram demo and durable queue pending. |
| Sandbox | 4 | PLAT-01 | [DockerSandboxIntegrationTest](../src/test/java/dev/burmalda/sandbox/DockerSandboxIntegrationTest.java): all 16 cases passed on Windows with Docker Desktop |
| Observability | 4 | PLAT-03 | Pending |
| Search | 1 | ENG-06 | Pending |
| Reminders | 1 | PLAT-03 | Pending |
| Personal calendar | 1 | PLAT-04 | Pending |
| External calendar | 1 | PLAT-04 | Pending |
| GitHub | 1 | ENG-05 | Pending |
| Optional extras | Up to 5 | Deferred | Pending |
