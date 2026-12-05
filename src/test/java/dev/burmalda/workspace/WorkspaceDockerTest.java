package dev.burmalda.workspace;

import com.google.gson.JsonParser;
import dev.burmalda.contract.ToolCall;
import dev.burmalda.sandbox.DockerSandboxExecutor;
import dev.burmalda.sandbox.SandboxConfig;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "BURMALDA_DOCKER_TESTS", matches = "true")
class WorkspaceDockerTest {
    @Test
    void createsListsAndReadsThroughProductionExecutor() throws Exception {
        var executor = new DockerSandboxExecutor(SandboxConfig.fromEnvironment(), new WorkspaceTools());
        var session = UUID.randomUUID();
        var write = executor.execute(session, new ToolCall("1", "edit_file",
                "{\"path\":\"marker-731.txt\",\"text\":\"buongiorno\",\"expected\":\"new\"}"));
        assertTrue(write.success(), () -> "edit_file failed: " + write.content());
        var list = executor.execute(session, new ToolCall("2", "list_files", "{\"path\":\".\"}"));
        assertTrue(list.success(), () -> "list_files failed: " + list.content());
        assertTrue(list.content().contains("marker-731.txt"), "File missing from listing");
        var read = executor.execute(session, new ToolCall("3", "read_file", "{\"path\":\"marker-731.txt\"}"));
        assertTrue(read.success(), () -> "read_file failed: " + read.content());
        var payload = JsonParser.parseString(read.content()).getAsJsonObject();
        assertEquals("buongiorno", payload.get("text").getAsString());
    }
}
