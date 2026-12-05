package dev.burmalda.sandbox;

import java.io.IOException;
import java.nio.file.Path;

/** Injectable container execution boundary. Only Docker implements it in production. */
@FunctionalInterface
interface ContainerRunner {
    Result run(String containerName, Path workspace, Shell shell, String script)
            throws IOException, InterruptedException;

    /** Output combines stdout and stderr; captured bytes are bounded by SandboxConfig. */
    record Result(int exitCode, boolean timedOut, boolean outputTruncated, String output) {}
}
