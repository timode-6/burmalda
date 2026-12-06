package dev.burmalda.mcp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway.ToolDefinition;
import dev.burmalda.contract.ToolCall;
import dev.burmalda.contract.ToolExecutor;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class GitHubTools implements ToolExecutor {
    private static final String NAME = "github_latest_commit";
    private static final String IMAGE = "ghcr.io/github/github-mcp-server";
    private final ToolExecutor delegate;
    private final String repository;
    private final String token;
    private final String docker;

    public GitHubTools(ToolExecutor delegate, Map<String, String> env) {
        this.delegate = delegate;
        token = env.getOrDefault("GITHUB_MCP_TOKEN", "").strip();
        repository = env.getOrDefault("BURMALDA_GITHUB_REPO", "").strip();
        docker = env.getOrDefault("BURMALDA_DOCKER_EXECUTABLE", "docker");
        if (!repository.isEmpty() && !repository.matches("[a-zA-Z0-9-]+/[a-zA-Z0-9_.-]+"))
            throw new IllegalArgumentException("Expected BURMALDA_GITHUB_REPO=owner/repository");
    }

    public List<ToolDefinition> definitions() {
        if (token.isEmpty() || repository.isEmpty()) return List.of();
        return List.of(new ToolDefinition(NAME, "Get the latest default-branch commit SHA and link for " + repository,
                "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}"));
    }

    @Override public Message.ToolResult execute(UUID session, ToolCall call) throws InterruptedException {
        if (!NAME.equals(call.name())) return delegate.execute(session, call);
        if (definitions().isEmpty()) return call.result(false, "GitHub MCP is not configured");
        String container = "burmalda-mcp-" + UUID.randomUUID();
        try {
            if (!JsonParser.parseString(call.argumentsJson()).getAsJsonObject().isEmpty())
                return call.result(false, "Expected empty arguments");
            var command = new ProcessBuilder(docker, "run", "--rm", "-i", "--name", container, "--pull=never",
                    "--cap-drop=ALL", "--security-opt=no-new-privileges", "-e", "GITHUB_PERSONAL_ACCESS_TOKEN",
                    "-e", "GITHUB_READ_ONLY=1", "-e", "GITHUB_TOOLS=list_commits", IMAGE);
            command.environment().put("GITHUB_PERSONAL_ACCESS_TOKEN", token);
            var args = new JsonObject();
            String[] parts = repository.split("/", 2);
            args.addProperty("owner", parts[0]);
            args.addProperty("repo", parts[1]);
            args.addProperty("perPage", 1);
            var result = StdioMcpClient.call(command, Duration.ofSeconds(30), "list_commits", args);
            return call.result(true, commit(result, repository));
        } catch (IOException failure) {
            return call.result(false, "GitHub MCP: " + failure.getMessage());
        } catch (RuntimeException invalid) {
            return call.result(false, "Unexpected GitHub tool arguments or response");
        } finally {
            // docker run's client can exit before the container on timeout or interruption.
            try {
                var cleanup = new ProcessBuilder(docker, "rm", "-f", container)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                if (!cleanup.waitFor(3, TimeUnit.SECONDS)) cleanup.destroyForcibly();
            } catch (IOException ignored) { /* --rm also cleans up on normal server exit */ }
        }
    }

    static String commit(JsonObject result, String repository) throws IOException {
        for (var block : result.getAsJsonArray("content")) {
            var item = block.getAsJsonObject();
            if (!"text".equals(item.get("type").getAsString())) continue;
            var parsed = JsonParser.parseString(item.get("text").getAsString());
            var rows = parsed.isJsonArray() ? parsed.getAsJsonArray() : parsed.getAsJsonObject().getAsJsonArray("commits");
            if (rows == null || rows.isEmpty()) throw new IOException("No commits returned");
            String sha = rows.get(0).getAsJsonObject().get("sha").getAsString();
            if (!sha.matches("[0-9a-fA-F]{40}")) throw new IOException("Invalid commit SHA");
            return sha + " https://github.com/" + repository + "/commit/" + sha;
        }
        throw new IOException("Missing commit data");
    }
}
