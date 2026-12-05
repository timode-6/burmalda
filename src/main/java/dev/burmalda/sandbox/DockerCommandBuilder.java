package dev.burmalda.sandbox;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Docker argument construction. Script text cannot change Docker isolation options. */
final class DockerCommandBuilder {
    private final SandboxConfig config;

    DockerCommandBuilder(SandboxConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    List<String> build(String containerName, Path workspace, Shell shell, String containerUser) {
        requireContainerName(containerName);
        Objects.requireNonNull(workspace, "workspace");
        Objects.requireNonNull(shell, "shell");
        if (containerUser == null || !containerUser.matches("[1-9][0-9]*:[0-9]+")) {
            throw new IllegalArgumentException("Container user must be a non-root numeric UID:GID");
        }
        Path absolute = workspace.toAbsolutePath().normalize();
        if (absolute.toString().contains(",")) {
            throw new IllegalArgumentException("Workspace path cannot contain commas");
        }

        var command = new ArrayList<>(List.of(
                config.dockerExecutable(), "run", "--rm", "--pull=never", "--init", "--interactive",
                "--name", containerName,
                "--network=none", "--read-only", "--cap-drop=ALL",
                "--security-opt=no-new-privileges", "--user=" + containerUser,
                "--memory=" + config.memoryMb() + "m",
                "--memory-swap=" + config.memoryMb() + "m",
                "--cpus=" + config.cpuLimit(), "--pids-limit=" + config.pidsLimit(),
                "--tmpfs=/tmp:rw,nosuid,size=64m", "--workdir=/workspace"
        ));

        command.addAll(List.of("--mount", "type=bind,source=" + absolute + ",target=/workspace"));

        command.addAll(List.of("--entrypoint", shell.executable(), config.image()));
        command.addAll(shell.flags());

        return List.copyOf(command);
    }

    static void requireContainerName(String name) {
        if (name == null || !name.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]*")) {
            throw new IllegalArgumentException("Invalid container name");
        }
    }
}
