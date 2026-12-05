package dev.burmalda.sandbox;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.ToolCall;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in executor tests. The test resolver does not define the engine's tool protocol. */
@EnabledIfEnvironmentVariable(named = "BURMALDA_DOCKER_TESTS", matches = "true")
class DockerSandboxIntegrationTest {
    @TempDir Path temporary;

    @ParameterizedTest
    @EnumSource(Shell.class)
    void executesBothShellsAndRemovesTheContainer(Shell shell) throws Exception {
        UUID session = UUID.randomUUID();
        var result = sandbox(Map.of()).execute(session, shell,
                shell == Shell.BASH ? "printf shell-ok" : "Write-Output shell-ok");
        assertTrue(result.success(), result.content());
        assertEquals("shell-ok", result.content().strip());
        assertNoContainer(session);
    }

    @ParameterizedTest
    @EnumSource(Shell.class)
    void preservesQuotesUnicodeAndMultilineStatements(Shell shell) throws Exception {
        String script = shell == Shell.BASH
                ? "printf '%s\\n' 'two \"quoted\" words' 'бурмалда'"
                : "if ($true) {\nWrite-Output 'two \"quoted\" words'\nWrite-Output 'бурмалда'\n}";
        var result = sandbox(Map.of()).execute(UUID.randomUUID(), shell, script);
        assertTrue(result.success(), result.content());
        assertTrue(result.content().contains("two \"quoted\" words"));
        assertTrue(result.content().contains("бурмалда"));
    }

    @Test
    void persistsFilesAndAllowsHostAndContainerEditsWithinOneSession() throws Exception {
        UUID first = UUID.randomUUID();
        var sandbox = sandbox(Map.of());
        var write = sandbox.execute(first, Shell.BASH, "printf hello > note.txt");
        assertTrue(write.success(), write.content());
        Path note = sandbox.config().workspaceRoot().resolve(first.toString()).resolve("note.txt");
        assertEquals("hello", Files.readString(note));
        Files.writeString(note, "host-edit");
        assertEquals("host-edit", sandbox.execute(first, Shell.BASH, "cat note.txt").content());
        var append = sandbox.execute(first, Shell.BASH, "printf '+container' >> note.txt");
        assertTrue(append.success(), append.content());
        assertEquals("host-edit+container", Files.readString(note));
        var separate = sandbox.execute(UUID.randomUUID(), Shell.BASH, "test ! -e note.txt");
        assertTrue(separate.success(), separate.content());
    }

    @Test
    void enforcesIsolationWithoutExposingCredentialsOrDockerSocket() throws Exception {
        var result = sandbox(Map.of()).execute(UUID.randomUUID(), Shell.BASH, """
                test "$(id -u)" -ne 0 &&
                test ! -e /var/run/docker.sock &&
                test -z "${OPENAI_API_KEY-}" &&
                test -z "${BURMALDA_GATEWAY_KEY-}" &&
                test "$(ls /sys/class/net)" = lo &&
                ! touch /must-not-write
                """);
        assertTrue(result.success(), result.content());
    }

    @Test
    void reportsExitCodeAndTruncatesVerboseOutput() throws Exception {
        var sandbox = sandbox(Map.of("BURMALDA_SANDBOX_MAX_OUTPUT_BYTES", "128"));
        var failed = sandbox.execute(UUID.randomUUID(), Shell.BASH, "echo error >&2; exit 7");
        assertFalse(failed.success());
        assertTrue(failed.content().startsWith("Exit code: 7\n"));
        assertTrue(failed.content().contains("error"));
        var verbose = sandbox.execute(UUID.randomUUID(), Shell.BASH,
                "head -c 100000 /dev/zero | tr '\\0' x");
        assertTrue(verbose.success(), verbose.content());
        assertEquals("Output truncated.\n" + "x".repeat(128), verbose.content());
    }

    @ParameterizedTest
    @EnumSource(Shell.class)
    void timeoutRemovesTheRunningContainer(Shell shell) throws Exception {
        UUID session = UUID.randomUUID();
        var result = sandbox(Map.of("BURMALDA_SANDBOX_TIMEOUT_SECONDS", "5")).execute(session, shell,
                shell == Shell.BASH ? "sleep 60" : "Start-Sleep -Seconds 60");
        assertFalse(result.success());
        assertTrue(result.content().contains("timed out"));
        assertNoContainer(session);
    }

    @Test
    void missingImageReturnsFailureWithoutHostFallback() throws Exception {
        UUID session = UUID.randomUUID();
        var result = sandbox(Map.of("BURMALDA_SANDBOX_IMAGE", "burmalda-sandbox:missing-" + UUID.randomUUID()))
                .execute(session, Shell.BASH, "echo must-not-run");
        assertFalse(result.success());
        assertTrue(result.content().startsWith("Exit code: 125\n"), result.content());
        assertNoContainer(session);
    }

    @ParameterizedTest
    @ValueSource(strings = {"if ($true) {", "Set-Content must-not-exist.txt changed\nif ($true) {",
            "Write-Output 'before'\nif ("})
    void malformedPowerShellFailsBeforeExecutingAnyStatement(String script) throws Exception {
        UUID session = UUID.randomUUID();
        var sandbox = sandbox(Map.of());
        var result = sandbox.execute(session, Shell.PWSH, script);
        assertFalse(result.success());
        assertTrue(result.content().startsWith("Exit code: 1\n"), result.content());
        assertFalse(Files.exists(sandbox.config().workspaceRoot().resolve(session.toString())
                .resolve("must-not-exist.txt")));
        assertFalse(result.content().contains("\u001b["));
        assertNoContainer(session);
    }

    @ParameterizedTest
    @ValueSource(strings = {"exit 7", "& /bin/bash -c 'exit 7'"})
    void powerShellPreservesExitCodes(String script) throws Exception {
        var result = sandbox(Map.of()).execute(UUID.randomUUID(), Shell.PWSH, script);
        assertFalse(result.success());
        assertTrue(result.content().startsWith("Exit code: 7\n"), result.content());
    }

    @Test
    void powerShellRuntimeErrorHasNoTerminalEscapes() throws Exception {
        var result = sandbox(Map.of()).execute(UUID.randomUUID(), Shell.PWSH, "Write-Error 'broken'");
        assertFalse(result.success());
        assertTrue(result.content().startsWith("Exit code: 1\n"));
        assertTrue(result.content().contains("broken"));
        assertFalse(result.content().contains("\u001b["));
    }

    private Harness sandbox(Map<String, String> overrides) {
        var environment = new HashMap<>(System.getenv());
        environment.put("BURMALDA_WORKSPACE", temporary.resolve("sessions").toString());
        environment.put("BURMALDA_SANDBOX_TIMEOUT_SECONDS", "20");
        environment.putAll(overrides);
        return new Harness(SandboxConfig.fromEnvironment(environment));
    }

    private record Harness(SandboxConfig config) {
        Message.ToolResult execute(UUID session, Shell shell, String script) throws InterruptedException {
            var executor = new DockerSandboxExecutor(config,
                    call -> new DockerSandboxExecutor.Command(shell, script));
            return executor.execute(session, new ToolCall("integration-call", "test-operation", "{}"));
        }
    }

    private void assertNoContainer(UUID session) throws Exception {
        var process = new ProcessBuilder(sandbox(Map.of()).config().dockerExecutable(),
                "ps", "--all", "--filter", "name=burmalda-" + session, "--format", "{{.Names}}")
                .redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(5, TimeUnit.SECONDS), "Docker container inspection timed out");
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), output);
            assertTrue(output.isBlank(), "Sandbox container was left behind: " + output);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
