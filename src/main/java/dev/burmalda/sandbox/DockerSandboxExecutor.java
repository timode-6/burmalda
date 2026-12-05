package dev.burmalda.sandbox;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.SandboxExecutor;
import dev.burmalda.contract.ToolCall;
import java.io.IOException;
import java.util.Objects;
import java.util.UUID;

/** Adapts the agreed SandboxExecutor contract to Docker without defining LLM tools. */
public final class DockerSandboxExecutor implements SandboxExecutor {
    private final CommandResolver commands;
    private final SessionWorkspaces workspaces;
    private final ContainerRunner runner;

    /** Supplied by the engine: accept known operations and decode their arguments. */
    @FunctionalInterface
    public interface CommandResolver {
        Command resolve(ToolCall call) throws IOException;
    }

    public record Command(Shell shell, String script) {
        public Command {
            if (shell == null || script == null || script.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("Expected a shell and a script without NUL characters");
            }
        }
    }

    public DockerSandboxExecutor(SandboxConfig config, CommandResolver commands) {
        this(config, commands, new DockerProcessRunner(config));
    }

    /** Allows deterministic tests without starting Docker or a host shell. */
    DockerSandboxExecutor(SandboxConfig config, CommandResolver commands, ContainerRunner runner) {
        Objects.requireNonNull(config, "config");
        this.commands = Objects.requireNonNull(commands, "commands");
        workspaces = new SessionWorkspaces(config.workspaceRoot());
        this.runner = Objects.requireNonNull(runner, "runner");
    }

    @Override
    public Message.ToolResult execute(UUID sessionId, ToolCall call) throws InterruptedException {
        Objects.requireNonNull(call, "call");

        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Sandbox call interrupted");
        if (sessionId == null) return call.result(false, "Missing service-issued session UUID");

        try {
            Command request = commands.resolve(call);
            if (request == null) return call.result(false, "No sandbox command for this call");

            var workspace = workspaces.resolve(sessionId);

            String containerName = "burmalda-" + sessionId + "-" + UUID.randomUUID();

            var result = runner.run(containerName, workspace, request.shell(), request.script());

            return call.result(!result.timedOut() && result.exitCode() == 0, describe(result));
        } catch (IllegalArgumentException e) {
            return call.result(false, "Invalid sandbox request: " + e.getMessage());
        } catch (IOException e) {
            var detail = new StringBuilder("Sandbox failed: ").append(e.getMessage());
            for (Throwable cleanupFailure : e.getSuppressed()) {
                detail.append("; cleanup failed: ").append(cleanupFailure.getMessage());
            }
            return call.result(false, detail.toString());
        }
    }

    private static String describe(ContainerRunner.Result result) {
        var content = new StringBuilder();

        if (result.timedOut()) content.append("Command timed out.\n");
        if (result.exitCode() != 0) content.append("Exit code: ").append(result.exitCode()).append('\n');
        if (result.outputTruncated()) content.append("Output truncated.\n");

        return content.append(result.output()).toString();
    }
}
