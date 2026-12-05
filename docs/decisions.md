# SET-01 decisions · 2026-12-04

Use Java 21, the bundled Gradle 9.1.0 wrapper and one application process. Keep the agent loop, native tool dispatch and MCP protocol implementation in project code. Use JDK HTTP and process APIs, JUnit for tests, and allow narrow transport, JSON, JDBC and telemetry dependencies when their implementation issues need them. This is the team's working interpretation of the library rule. Instructor confirmation remains open.

## Engine and platform handoff

- ENG-01 owns ModelGateway and the loop. Each model turn receives instructions, ordered history and tool definitions. Append the assistant message before executing its calls. Append one ToolResult per call in order, preserving the gateway ID even on failure. Only the gateway adapter knows the LiteLLM endpoint. Provider credentials belong to the proxy.
- PLAT-01 supplies LiteLLM and implements SandboxExecutor for sandbox-backed tools. Resolve the workspace from the service-issued session UUID. Dispatch only registered operations. Handle ordinary errors, timeouts and sandbox startup failures as failed tool results. Propagate interruption. Run shell and agent-generated code inside Docker with no host fallback.
- PLAT-02 implements SessionService for the single configured owner. CLI and Telegram use the same active UUID. Channel is delivery metadata. Authenticate before enqueueing, serialize work per session, persist completed turns and return the final reply to the originating channel. Use PostgreSQL for sessions and the shared queue, adding pgvector for ENG-04.
- Use Bash and PowerShell 7 in the sandbox. The release owner still needs to verify the grader's native Windows expectations. Use OTel for traces. Set the actual proxy alias, budget and owner identity through deployment configuration when known.

## First integration check

ENG-01 and PLAT-01 can start independently against the Java contracts. Their first joint check is a file listing requested by a real gateway tool call, executed in the sandbox and returned in the final answer. The current ContractExample uses fakes. Cross-channel persistence belongs to PLAT-02.

PLAT-01 implementation: create `DockerSandboxExecutor` with `SandboxConfig` and an engine-provided `CommandResolver` that returns a shell and script for accepted tool calls. The executor preserves call IDs, mounts only the session folder and returns text output/errors; tool names and JSON schemas remain the engine's responsibility. All container definitions are in `infra/compose.yml`; Ollama runs separately. The `main` and `fast` routes share `qwen2.5:7b`. `DefaultSessionService` wraps `AgentLoop` with one shared queue and saves completed turns through `PostgresSessionStore`. Main connects ENG-02 WorkspaceTools through this service; workspace-read excludes edit tools. Session UUIDs come from the service rather than CLI arguments. The embedding route remains pending. Setup and verification status are in README.md.
