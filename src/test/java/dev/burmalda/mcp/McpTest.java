package dev.burmalda.mcp;

import com.google.gson.JsonObject;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class McpTest {
    private static JsonObject call(String scenario, Duration timeout) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classes = Path.of(FakeMcpServer.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        String gson = Path.of(JsonObject.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        var command = new ProcessBuilder(java, "-cp", classes + File.pathSeparator + gson, FakeMcpServer.class.getName(), scenario);
        var args = new JsonObject();
        args.addProperty("repo", "demo");
        return StdioMcpClient.call(command, timeout, "list_commits", args);
    }

    @Test void initializesDiscoversAndCallsOverStdio() throws Exception {
        String sha = "a".repeat(40);
        assertEquals(sha + " https://github.com/team/demo/commit/" + sha,
                GitHubTools.commit(call("ok", Duration.ofSeconds(5)), "team/demo"));
    }

    @Test void rejectsToolErrorsAndMismatchedIds() {
        for (String scenario : new String[]{"wrong-id", "error"}) {
            assertThrows(IOException.class, () -> call(scenario, Duration.ofSeconds(5)));
        }
    }

    @Test void timesOutWhenServerNeverResponds() {
        var failure = assertThrows(IOException.class, () -> call("hang", Duration.ofMillis(300)));
        assertEquals("MCP deadline exceeded", failure.getMessage());
    }
}
