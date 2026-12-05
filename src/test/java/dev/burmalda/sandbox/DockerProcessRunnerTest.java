package dev.burmalda.sandbox;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class DockerProcessRunnerTest {
    @TempDir Path workspace;
    @Test
    void capturesOutputAndAcceptsAnAlreadyRemovedContainer() throws Exception {
        var shell = new FakeProcess("hello\n", 0);
        var alreadyRemoved = new FakeProcess("Error: No such container: test", 1);
        var launcher = new FakeLauncher(shell, alreadyRemoved);

        var result = runner(launcher, 1024).run("test", workspace, Shell.BASH, "echo hello");

        assertEquals("hello\n", result.output());
        assertEquals(0, result.exitCode());
        assertFalse(result.timedOut());
        assertEquals(List.of("docker", "rm", "--force", "test"), launcher.commands.get(1));
        var run = launcher.commands.getFirst();
        assertTrue(run.contains("type=bind,source=" + workspace.toAbsolutePath()
                + ",target=/workspace"));
        assertFalse(run.contains("--env"));
    }

    @Test
    void drainsLargeOutputWhileRetainingOnlyTheConfiguredLimit() throws Exception {
        var process = new FakeProcess("x".repeat(1_000_000), 0);
        var result = runner(new FakeLauncher(process, new FakeProcess("", 0)), 128)
                .run("test", workspace, Shell.BASH, "verbose command");

        assertEquals("x".repeat(128), result.output());
        assertTrue(result.outputTruncated());
        assertEquals(0, process.stdout.available());
    }

    @Test
    void timeoutKillsTheClientAndRemovesTheNamedContainer() throws Exception {
        var process = new FakeProcess("partial", 0);
        process.timeout = true;
        var launcher = new FakeLauncher(process, new FakeProcess("", 0));

        var result = runner(launcher, 1024).run("test", workspace, Shell.BASH, "sleep 30");

        assertTrue(result.timedOut());
        assertEquals(-1, result.exitCode());
        assertTrue(process.destroyed);
        assertEquals(List.of("docker", "rm", "--force", "test"), launcher.commands.getLast());
    }

    @Test
    void interruptionCleansUpAndIsPropagated() {
        var process = new FakeProcess("", 0);
        process.interrupted = true;
        var launcher = new FakeLauncher(process, new FakeProcess("", 0));

        assertThrows(InterruptedException.class, () -> runner(launcher, 1024)
                .run("test", workspace, Shell.BASH, "sleep 30"));

        assertTrue(process.destroyed);
        assertEquals(List.of("docker", "rm", "--force", "test"), launcher.commands.getLast());
    }

    @Test
    void cleanupFailureIsNotReportedAsSuccessfulExecution() {
        var launcher = new FakeLauncher(new FakeProcess("ok", 0),
                new FakeProcess("access denied", 1));

        var failure = assertThrows(IOException.class, () -> runner(launcher, 1024)
                .run("test", workspace, Shell.BASH, "echo ok"));

        assertTrue(failure.getMessage().contains("Cannot confirm container cleanup"));
    }

    @Test
    void cleanupHasItsOwnTimeout() {
        var cleanup = new FakeProcess("", 0);
        cleanup.timeout = true;
        var launcher = new FakeLauncher(new FakeProcess("ok", 0), cleanup);

        assertThrows(IOException.class, () -> runner(launcher, 1024)
                .run("test", workspace, Shell.BASH, "echo ok"));
        assertTrue(cleanup.destroyed);
    }

    @Test
    void missingDockerOnlyAttemptsDockerAndNeverAHostShell() {
        var commands = new ArrayList<List<String>>();
        DockerProcessRunner.ProcessLauncher launcher = command -> {
            commands.add(command);
            throw new IOException("Docker executable not found");
        };

        var failure = assertThrows(IOException.class, () -> runner(launcher, 1024)
                .run("test", workspace, Shell.BASH, "echo ok"));

        assertEquals(2, commands.size());
        assertTrue(commands.stream().allMatch(command -> command.getFirst().equals("docker")));
        assertEquals(1, failure.getSuppressed().length);
    }

    @Test
    void rejectsMountOptionInjectionBeforeLaunchingAnything() throws IOException {
        var launcher = new FakeLauncher();
        Path invalid = Files.createDirectory(workspace.resolve("directory,readonly"));

        assertThrows(IllegalArgumentException.class, () -> runner(launcher, 1024)
                .run("test", invalid, Shell.BASH, "echo ok"));
        assertTrue(launcher.commands.isEmpty());
    }

    @Test
    void interruptionDuringCleanupIsNotHiddenByTheOriginalStartupFailure() {
        var cleanup = new FakeProcess("", 0);
        cleanup.interrupted = true;
        DockerProcessRunner.ProcessLauncher launcher = command -> {
            if (command.get(1).equals("run")) throw new IOException("startup failed");
            return cleanup;
        };

        var failure = assertThrows(InterruptedException.class, () -> runner(launcher, 1024)
                .run("test", workspace, Shell.BASH, "echo ok"));

        assertEquals(1, failure.getSuppressed().length);
        assertInstanceOf(IOException.class, failure.getSuppressed()[0]);
        assertTrue(cleanup.destroyed);
    }

    @Test
    void sendsQuotesAndMultilineScriptThroughStdinWithoutAddingItToArguments() throws Exception {
        String script = "echo \"two words\"\necho '$literal' # бурмалда";
        var process = new FakeProcess("", 0);
        var launcher = new FakeLauncher(process, new FakeProcess("", 0));

        runner(launcher, 1024).run("test", workspace, Shell.BASH, script);

        assertEquals(script, process.stdin.toString(StandardCharsets.UTF_8));
        assertFalse(launcher.commands.getFirst().contains(script));
    }

    private static DockerProcessRunner runner(DockerProcessRunner.ProcessLauncher launcher, int outputLimit) {
        return new DockerProcessRunner(SandboxConfig.fromEnvironment(
                Map.of("BURMALDA_SANDBOX_MAX_OUTPUT_BYTES", Integer.toString(outputLimit))), launcher);
    }

    private static final class FakeLauncher implements DockerProcessRunner.ProcessLauncher {
        private final ArrayDeque<Process> processes = new ArrayDeque<>();
        final List<List<String>> commands = new ArrayList<>();

        FakeLauncher(Process... processes) {
            this.processes.addAll(List.of(processes));
        }

        @Override public Process start(List<String> command) {
            commands.add(command);
            return processes.removeFirst();
        }
    }

    private static final class FakeProcess extends Process {
        final ByteArrayInputStream stdout;
        final ByteArrayOutputStream stdin = new ByteArrayOutputStream();
        private final int code;
        private boolean alive = true;
        boolean timeout;
        boolean interrupted;
        boolean destroyed;

        FakeProcess(String output, int code) {
            stdout = new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8));
            this.code = code;
        }

        @Override public OutputStream getOutputStream() { return stdin; }
        @Override public InputStream getInputStream() { return stdout; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() throws InterruptedException {
            if (interrupted) throw new InterruptedException("cancelled");
            alive = false;
            return code;
        }
        @Override public boolean waitFor(long value, TimeUnit unit) throws InterruptedException {
            if (interrupted) throw new InterruptedException("cancelled");
            if (timeout && !destroyed) return false;
            alive = false;
            return true;
        }
        @Override public int exitValue() {
            if (alive) throw new IllegalThreadStateException();
            return code;
        }
        @Override public void destroy() { destroyed = true; alive = false; }
        @Override public Process destroyForcibly() { destroy(); return this; }
        @Override public boolean isAlive() { return alive; }
    }
}
