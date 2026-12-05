package dev.burmalda.sandbox;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Starts only the Docker CLI, drains output concurrently and removes its named container. */
final class DockerProcessRunner implements ContainerRunner {
    private static final Duration CLEANUP_TIMEOUT = Duration.ofSeconds(5);
    private final SandboxConfig config;
    private final DockerCommandBuilder commands;
    private final ProcessLauncher launcher;

    DockerProcessRunner(SandboxConfig config) {
        this(config, command -> new ProcessBuilder(command).redirectErrorStream(true).start());
    }

    /** Package-private process boundary for deterministic lifecycle tests. */
    DockerProcessRunner(SandboxConfig config, ProcessLauncher launcher) {
        this.config = Objects.requireNonNull(config, "config");
        commands = new DockerCommandBuilder(config);
        this.launcher = Objects.requireNonNull(launcher, "launcher");
    }

    @Override
    public Result run(String containerName, Path workspace, Shell shell, String script)
            throws IOException, InterruptedException {
        Objects.requireNonNull(workspace, "workspace");
        Objects.requireNonNull(script, "script");

        var command = commands.build(containerName, workspace, shell, SessionWorkspaces.containerUser(workspace));
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Sandbox call interrupted");

        Result result;

        try {
            byte[] input = script.getBytes(StandardCharsets.UTF_8);
            result = runProcess(command, config.timeout(), config.maxOutputBytes(), input);
        } catch (IOException | InterruptedException | RuntimeException failure) {
            cleanupAfterFailure(containerName, failure);
            throw failure;
        }

        removeContainer(containerName);

        return result;
    }

    private void cleanupAfterFailure(String name, Exception failure) throws InterruptedException {
        try {
            removeContainer(name);
        } catch (InterruptedException cleanupFailure) {
            if (!(failure instanceof InterruptedException)) {
                cleanupFailure.addSuppressed(failure);
                throw cleanupFailure;
            }
            failure.addSuppressed(cleanupFailure);
        } catch (IOException cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }

    private void removeContainer(String name) throws IOException, InterruptedException {
        var cleanup = runProcess(List.of(config.dockerExecutable(), "rm", "--force", name),
                CLEANUP_TIMEOUT, 4096, new byte[0]);

        if (cleanup.timedOut()) throw new IOException("Container cleanup timed out: " + name);
        if (cleanup.exitCode() != 0
                && !cleanup.output().toLowerCase(Locale.ROOT).contains("no such container")) {
            throw new IOException("Cannot confirm container cleanup: " + name + "; " + cleanup.output());
        }
    }

    private Result runProcess(List<String> command, Duration timeout, int outputLimit, byte[] input)
            throws IOException, InterruptedException {

        Process process = launcher.start(command);

        var output = new BoundedOutput(outputLimit);
        var readFailure = new AtomicReference<IOException>();
        var writeFailure = new AtomicReference<IOException>();

        Thread reader = readOutput(process, output, readFailure);
        Thread writer = writeInput(process, input, writeFailure);

        try {
            boolean finished = waitForProcess(process, timeout);
            awaitTransfer(reader, "output");
            awaitTransfer(writer, "input");
            if (finished && readFailure.get() != null) throw readFailure.get();
            if (finished && process.exitValue() == 0 && writeFailure.get() != null) throw writeFailure.get();
            return new Result(finished ? process.exitValue() : -1, !finished,
                    output.truncated(), output.text());
        } finally {
            closeProcess(process, reader, writer);
        }
    }

    private static Thread readOutput(Process process, BoundedOutput output,
                                     AtomicReference<IOException> failure) {
        // Dedicated daemon threads handle the blocking process pipes.
        return Thread.ofPlatform().daemon().name("burmalda-docker-output").start(() -> {
            try (InputStream stream = process.getInputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = stream.read(buffer)) != -1) output.append(buffer, count);
            } catch (IOException e) {
                failure.set(e);
            }
        });
    }

    private static Thread writeInput(Process process, byte[] input, AtomicReference<IOException> failure) {
        return Thread.ofPlatform().daemon().name("burmalda-docker-input").start(() -> {
            try (var stream = process.getOutputStream()) {
                stream.write(input);
            } catch (IOException e) {
                failure.set(e);
            }
        });
    }

    private static boolean waitForProcess(Process process, Duration timeout)
            throws IOException, InterruptedException {
        boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);

        if (!finished) {
            process.destroyForcibly();
            if (!process.waitFor(1, TimeUnit.SECONDS)) throw new IOException("Docker CLI did not stop");
        }
        return finished;
    }

    private static void awaitTransfer(Thread thread, String direction) throws IOException, InterruptedException {
        thread.join(1000);
        if (thread.isAlive()) throw new IOException("Docker " + direction + " stream did not close");
    }

    private static void closeProcess(Process process, Thread reader, Thread writer) {
        if (process.isAlive()) process.destroyForcibly();
        try {
            process.getInputStream().close();
        } catch (IOException ignored) {
            // Lifecycle errors are reported by wait/read or the mandatory container cleanup.
        }
        reader.interrupt();
        writer.interrupt();
    }

    @FunctionalInterface
    interface ProcessLauncher {
        Process start(List<String> command) throws IOException;
    }

    private static final class BoundedOutput {
        private final int limit;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private boolean truncated;

        BoundedOutput(int limit) {
            this.limit = limit;
        }

        synchronized void append(byte[] buffer, int count) {
            int keep = Math.min(count, limit - bytes.size());
            bytes.write(buffer, 0, keep);
            if (keep < count) truncated = true;
            // Continue draining after the limit so a verbose child cannot block on a full pipe.
        }

        synchronized String text() {
            return bytes.toString(StandardCharsets.UTF_8);
        }

        synchronized boolean truncated() {
            return truncated;
        }
    }
}
