package dev.burmalda.sandbox;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

/** Allowlisted container programs that read noninteractive scripts from standard input. */
public enum Shell {
    BASH("/bin/bash", List.of("--noprofile", "--norc", "-s")),
    PWSH("/usr/bin/pwsh", powerShellFlags());

    private final String executable;
    private final List<String> flags;

    Shell(String executable, List<String> flags) {
        this.executable = executable;
        this.flags = List.copyOf(flags);
    }

    public String executable() {
        return executable;
    }

    public List<String> flags() {
        return flags;
    }

    private static List<String> powerShellFlags() {
        try (var stream = Shell.class.getResourceAsStream("/sandbox/pwsh-bootstrap.ps1")) {
            if (stream == null) throw new IllegalStateException("Missing PowerShell bootstrap resource");

            String bootstrap = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            String encoded = Base64.getEncoder().encodeToString(bootstrap.getBytes(StandardCharsets.UTF_16LE));

            return List.of("-NoLogo", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load PowerShell bootstrap", e);
        }
    }
}
