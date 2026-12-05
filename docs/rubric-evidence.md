# Module 1 rubric evidence
Update status, test and demo links as each feature merges. PLAT-01 verified on 2026-12-05: 79 tests passed, two POSIX checks skipped on Windows with Docker Desktop. Other stages remain pending.

| Criterion | Points | Issue | Evidence |
|---|---:|---|---|
| Filesystem, AGENTS.md, SKILL.md, directory tree | 5 | ENG-02 | [Workspace tests](../src/test/python/test_workspace_tools.py) passed for scoped instructions, lazy skill loading, file edits, and path restrictions. [Docker integration test](../src/test/java/dev/burmalda/workspace/WorkspaceDockerTest.java) passed. In the live demo, the agent created `marker-731.txt`, then a fresh read-only run listed it and read `buongiorno`. |
| Gateway client and native tool calling | 5 | ENG-01 | Pending |
| MCP | 5 | ENG-05 | Pending |
| Shell/OS, Linux and PowerShell 7+ | 5 | PLAT-01 | [Docker tests](../src/test/java/dev/burmalda/sandbox/DockerSandboxIntegrationTest.java): Bash and PowerShell 7 in Linux containers; native Windows/macOS scope remains open |
| User interface | 5 | PLAT-02 | Pending |
| Context and compaction | 5 | ENG-03 | Pending |
| Gateway budgets, routing, logs | 4 | PLAT-01 | [LiteLLM config](../infra/litellm.yml): main/fast routing, authentication and tool-call round trip verified; three calls / 479 tokens persisted in DB; 20 USD/month budget and reset time confirmed through API |
| Short and long-term vector memory | 4 | ENG-04, PLAT-02 | Pending |
| Shared channels and queue | 4 | PLAT-02, PLAT-03 | Pending |
| Sandbox | 4 | PLAT-01 | [DockerSandboxIntegrationTest](../src/test/java/dev/burmalda/sandbox/DockerSandboxIntegrationTest.java): all 16 cases passed on Windows with Docker Desktop |
| Observability | 4 | PLAT-03 | Pending |
| Search | 1 | ENG-06 | Pending |
| Reminders | 1 | PLAT-03 | Pending |
| Personal calendar | 1 | PLAT-04 | Pending |
| External calendar | 1 | PLAT-04 | Pending |
| GitHub | 1 | ENG-05 | Pending |
| Optional extras | Up to 5 | Deferred | Pending |
