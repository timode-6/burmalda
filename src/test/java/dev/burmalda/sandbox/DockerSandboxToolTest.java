package dev.burmalda.sandbox;

import dev.burmalda.contract.ToolCall;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class DockerSandboxToolTest {
    @TempDir Path temporary;

    @Test
    void delegatesToolCallDecodingToTheEngineAndPreservesCallId() throws Exception {
        UUID session = UUID.randomUUID();
        var call = new ToolCall("call-42", "engine_defined_operation", "{\"value\":\"unchanged\"}");
        var executor = new DockerSandboxExecutor(config(), request -> {
            assertSame(call, request);
            return new DockerSandboxExecutor.Command(Shell.BASH, "echo hello");
        }, (name, workspace, shell, script) -> {
            assertTrue(name.startsWith("burmalda-" + session + "-"));
            assertEquals(temporary.toRealPath().resolve(session.toString()), workspace);
            assertEquals(Shell.BASH, shell);
            assertEquals("echo hello", script);
            return new ContainerRunner.Result(0, false, false, "hello\n");
        });

        var result = executor.execute(session, call);

        assertTrue(result.success());
        assertEquals(call.id(), result.callId());
        assertEquals("hello\n", result.content());
    }

    @Test
    void reportsExitCodeAndTruncation() throws Exception {
        var executor = new DockerSandboxExecutor(config(), call -> command(),
                (name, workspace, shell, script) -> new ContainerRunner.Result(7, false, true, "error"));

        var result = executor.execute(UUID.randomUUID(), call());

        assertFalse(result.success());
        assertEquals("call-42", result.callId());
        assertEquals("Exit code: 7\nOutput truncated.\nerror", result.content());
    }

    @Test
    void timeoutCannotBeReportedAsSuccess() throws Exception {
        var executor = new DockerSandboxExecutor(config(), call -> command(),
                (name, workspace, shell, script) -> new ContainerRunner.Result(0, true, false, ""));

        var result = executor.execute(UUID.randomUUID(), call());

        assertFalse(result.success());
        assertTrue(result.content().contains("timed out"));
    }

    @Test
    void missingSessionUnmappedAndRejectedCallsNeverLaunchAContainer() throws Exception {
        ContainerRunner runner = (name, workspace, shell, script) -> {
            throw new AssertionError("Rejected calls must not execute");
        };
        var unmapped = new DockerSandboxExecutor(config(), request -> null, runner);
        var rejected = new DockerSandboxExecutor(config(), request -> {
            throw new IllegalArgumentException("Unknown operation");
        }, runner);

        assertFalse(unmapped.execute(null, call()).success());
        assertFalse(unmapped.execute(UUID.randomUUID(), call()).success());
        var result = rejected.execute(UUID.randomUUID(), call());
        assertFalse(result.success());
        assertEquals("call-42", result.callId());
        assertTrue(result.content().contains("Unknown operation"));
    }

    @Test
    void returnsExecutionAndCleanupErrorsWithoutHostFallback() throws Exception {
        var executor = new DockerSandboxExecutor(config(), request -> command(),
                (name, workspace, shell, script) -> {
                    var failure = new IOException("Docker unavailable");
                    failure.addSuppressed(new IOException("cleanup unavailable"));
                    throw failure;
                });

        var result = executor.execute(UUID.randomUUID(), call());

        assertFalse(result.success());
        assertEquals("call-42", result.callId());
        assertTrue(result.content().contains("Docker unavailable"));
        assertTrue(result.content().contains("cleanup unavailable"));
    }

    @Test
    void propagatesInterruption() {
        var executor = new DockerSandboxExecutor(config(), request -> command(),
                (name, workspace, shell, script) -> { throw new InterruptedException("cancelled"); });

        assertThrows(InterruptedException.class, () -> executor.execute(UUID.randomUUID(), call()));
    }

    private SandboxConfig config() {
        return SandboxConfig.fromEnvironment(Map.of("BURMALDA_WORKSPACE", temporary.toString()));
    }

    private static DockerSandboxExecutor.Command command() {
        return new DockerSandboxExecutor.Command(Shell.BASH, "echo hello");
    }

    private static ToolCall call() {
        return new ToolCall("call-42", "engine_defined_operation", "{}");
    }
}