package dev.burmalda.sandbox;

import dev.burmalda.config.ApplicationEnvironment;
import java.time.Duration;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;

/** Trusted application settings; these are never supplied by a model tool call. */
public record SandboxConfig(
        String dockerExecutable,
        String image,
        int memoryMb,
        double cpuLimit,
        int pidsLimit,
        Duration timeout,
        int maxOutputBytes,
        Path workspaceRoot
) {

    public SandboxConfig {
        requireText(dockerExecutable, "dockerExecutable");
        requireText(image, "image");

        if (image.startsWith("-") || image.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("image must be an image reference, not Docker options");
        }

        if (memoryMb <= 0) throw new IllegalArgumentException("memoryMb must be positive");

        if (!Double.isFinite(cpuLimit) || cpuLimit <= 0) {
            throw new IllegalArgumentException("cpuLimit must be finite and positive");
        }

        if (pidsLimit <= 0) throw new IllegalArgumentException("pidsLimit must be positive");

        if (timeout == null) {
            throw new IllegalArgumentException("timeout must be at least one millisecond");
        }

        try {
            if (timeout.toMillis() < 1) {
                throw new IllegalArgumentException("timeout must be at least one millisecond");
            }
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("timeout is too large", e);
        }

        if (maxOutputBytes <= 0) throw new IllegalArgumentException("maxOutputBytes must be positive");

        Objects.requireNonNull(workspaceRoot, "workspaceRoot");

        if (workspaceRoot.toString().isBlank() || workspaceRoot.toString().contains(",")
                || workspaceRoot.toString().contains("\n") || workspaceRoot.toString().contains("\r")) {
            throw new IllegalArgumentException("workspaceRoot must be nonblank and contain no commas or line breaks");
        }
    }

    /** Application environment overrides local .env settings. */
    public static SandboxConfig fromEnvironment() {
        return fromEnvironment(ApplicationEnvironment.load());
    }

    /** Explicit environment input also allows deterministic, offline tests. */
    public static SandboxConfig fromEnvironment(Map<String, String> environment) {
        Objects.requireNonNull(environment, "environment");
        return new SandboxConfig(
                environment.getOrDefault("BURMALDA_DOCKER_EXECUTABLE", "docker"),
                environment.getOrDefault("BURMALDA_SANDBOX_IMAGE", "burmalda-sandbox:dev"),
                integer(environment, "BURMALDA_SANDBOX_MEMORY_MB", "512"),
                cpuLimit(environment),
                integer(environment, "BURMALDA_SANDBOX_PIDS_LIMIT", "64"),
                Duration.ofSeconds(timeoutSeconds(environment)),
                integer(environment, "BURMALDA_SANDBOX_MAX_OUTPUT_BYTES", "65536"),
                Path.of(environment.getOrDefault("BURMALDA_WORKSPACE", "./workspace"))
        );
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank() || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(name + " must be nonblank and contain no NUL characters");
        }
    }

    private static int integer(Map<String, String> environment, String name, String fallback) {
        try {
            return Integer.parseInt(environment.getOrDefault(name, fallback));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be an integer", e);
        }
    }

    private static long timeoutSeconds(Map<String, String> environment) {
        String name = "BURMALDA_SANDBOX_TIMEOUT_SECONDS";
        try {
            return Long.parseLong(environment.getOrDefault(name, "30"));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be an integer number of seconds", e);
        }
    }

    private static double cpuLimit(Map<String, String> environment) {
        String name = "BURMALDA_SANDBOX_CPUS";
        try {
            return Double.parseDouble(environment.getOrDefault(name, "1"));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a number", e);
        }
    }
}
