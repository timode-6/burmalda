package dev.burmalda.sandbox;

import java.time.Duration;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class SandboxConfigTest {
    @Test
    void loadsDefaultsWhenEnvironmentIsEmpty() {
        assertEquals(
                new SandboxConfig("docker", "burmalda-sandbox:dev", 512, 1, 64,
                        Duration.ofSeconds(30), 65536, Path.of("./workspace")),
                SandboxConfig.fromEnvironment(Map.of())
        );
    }

    @Test
    void loadsExplicitEnvironmentIncludingExecutablePathWithSpaces() {
        var environment = Map.of(
                "BURMALDA_DOCKER_EXECUTABLE", "C:\\Program Files\\Docker\\docker.exe",
                "BURMALDA_SANDBOX_IMAGE", "localhost:5000/burmalda:sandbox",
                "BURMALDA_SANDBOX_MEMORY_MB", "256",
                "BURMALDA_SANDBOX_CPUS", "0.5",
                "BURMALDA_SANDBOX_PIDS_LIMIT", "32",
                "BURMALDA_SANDBOX_TIMEOUT_SECONDS", "15",
                "BURMALDA_SANDBOX_MAX_OUTPUT_BYTES", "4096",
                "BURMALDA_WORKSPACE", "custom-workspace"
        );

        assertEquals(
                new SandboxConfig("C:\\Program Files\\Docker\\docker.exe",
                        "localhost:5000/burmalda:sandbox", 256, 0.5, 32,
                        Duration.ofSeconds(15), 4096, Path.of("custom-workspace")),
                SandboxConfig.fromEnvironment(environment)
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "", "unlimited", "2147483648"})
    void rejectsInvalidIntegerLimits(String value) {
        for (String key : new String[]{
                "BURMALDA_SANDBOX_MEMORY_MB",
                "BURMALDA_SANDBOX_PIDS_LIMIT",
                "BURMALDA_SANDBOX_MAX_OUTPUT_BYTES"
        }) {
            assertThrows(IllegalArgumentException.class,
                    () -> SandboxConfig.fromEnvironment(Map.of(key, value)), key);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-0.5", "NaN", "Infinity", "-Infinity", "", "unlimited"})
    void rejectsInvalidCpuLimit(String value) {
        assertThrows(IllegalArgumentException.class,
                () -> SandboxConfig.fromEnvironment(Map.of("BURMALDA_SANDBOX_CPUS", value)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "", "1.5", "9223372036854775807"})
    void rejectsInvalidOrOverflowingTimeout(String value) {
        assertThrows(IllegalArgumentException.class,
                () -> SandboxConfig.fromEnvironment(Map.of("BURMALDA_SANDBOX_TIMEOUT_SECONDS", value)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "--privileged", "sandbox:dev --network=host", "sandbox\nimage"})
    void rejectsBlankOrOptionLikeImage(String value) {
        assertThrows(IllegalArgumentException.class,
                () -> SandboxConfig.fromEnvironment(Map.of("BURMALDA_SANDBOX_IMAGE", value)));
    }

    @Test
    void rejectsBlankExecutableAndNulCharacters() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> SandboxConfig.fromEnvironment(Map.of("BURMALDA_DOCKER_EXECUTABLE", " "))),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> SandboxConfig.fromEnvironment(Map.of("BURMALDA_DOCKER_EXECUTABLE", "docker\0"))),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> SandboxConfig.fromEnvironment(Map.of("BURMALDA_SANDBOX_IMAGE", "image\0")))
        );
    }

    @Test
    void validatesTimeoutAlsoWhenConstructedDirectly() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new SandboxConfig("docker", "sandbox:dev", 512, 1, 64, null, 1024,
                                Path.of("./workspace"))),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new SandboxConfig("docker", "sandbox:dev", 512, 1, 64,
                                Duration.ofNanos(1), 1024, Path.of("./workspace")))
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "workspace,readonly"})
    void rejectsInvalidWorkspacePath(String value) {
        assertThrows(IllegalArgumentException.class,
                () -> SandboxConfig.fromEnvironment(Map.of("BURMALDA_WORKSPACE", value)));
    }
}
