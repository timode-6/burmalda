package dev.burmalda.sandbox;

import java.time.Duration;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class DockerCommandBuilderTest {
    @ParameterizedTest
    @EnumSource(Shell.class)
    void selectsShellForStandardInput(Shell shell) {
        var builder = new DockerCommandBuilder(SandboxConfig.fromEnvironment(Map.of()));
        var command = builder.build("burmalda-test", Path.of("workspace"), shell, "10001:10001");

        int entrypointIndex = command.indexOf("--entrypoint");
        assertEquals(shell.executable(), command.get(entrypointIndex + 1));
        assertEquals("burmalda-sandbox:dev", command.get(entrypointIndex + 2));
        assertEquals(shell.flags(), command.subList(entrypointIndex + 3, command.size()));
        assertTrue(command.contains("--interactive"));
    }

    @Test
    void configurableResourcesKeepMandatoryIsolationAndUseDockerDirectly() {
        String dockerPath = "C:\\Program Files\\Docker\\docker.exe";
        var config = new SandboxConfig(dockerPath, "sandbox:custom", 256, 0.5, 32,
                Duration.ofSeconds(15), 4096, Path.of("./workspace"));
        var command = new DockerCommandBuilder(config)
                .build("burmalda-test", Path.of("workspace"), Shell.BASH, "10001:10001");

        assertEquals(List.of(dockerPath, "run"), command.subList(0, 2));
        assertTrue(command.containsAll(List.of(
                "--rm", "--pull=never", "--network=none", "--read-only",
                "--cap-drop=ALL", "--security-opt=no-new-privileges",
                "--user=10001:10001", "--tmpfs=/tmp:rw,nosuid,size=64m",
                "--memory=256m", "--cpus=0.5", "--pids-limit=32"
        )));
        assertEquals("burmalda-test", command.get(command.indexOf("--name") + 1));
        assertTrue(command.contains("sandbox:custom"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "--privileged", "test/name", "test name", "test\nname"})
    void rejectsInvalidContainerName(String name) {
        var builder = new DockerCommandBuilder(SandboxConfig.fromEnvironment(Map.of()));

        assertThrows(IllegalArgumentException.class,
                () -> builder.build(name, Path.of("workspace"), Shell.BASH, "10001:10001"));
    }

    @Test
    void rejectsMissingRequestParts() {
        var builder = new DockerCommandBuilder(SandboxConfig.fromEnvironment(Map.of()));

        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> builder.build(null, Path.of("workspace"), Shell.BASH, "10001:10001")),
                () -> assertThrows(NullPointerException.class,
                        () -> builder.build("test", Path.of("workspace"), null, "10001:10001")),
                () -> assertThrows(NullPointerException.class,
                        () -> builder.build("test", null, Shell.BASH, "10001:10001"))
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"0:0", "--privileged", "", "user:group"})
    void rejectsRootAndInvalidContainerUsers(String user) {
        var builder = new DockerCommandBuilder(SandboxConfig.fromEnvironment(Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> builder.build("test", Path.of("workspace"), Shell.BASH, user));
    }
}
