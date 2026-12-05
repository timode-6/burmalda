package dev.burmalda;

import com.google.gson.Gson;
import dev.burmalda.contract.Message;
import dev.burmalda.engine.AgentLoop;
import dev.burmalda.engine.LiteLlmGateway;
import dev.burmalda.sandbox.DockerSandboxExecutor;
import dev.burmalda.sandbox.SandboxConfig;
import dev.burmalda.workspace.WorkspaceTools;
import java.util.List;
import java.util.UUID;
import java.util.Set;

public final class Main {
    private Main() {}

    public static String banner() {
        return "бурмалда — personal AI assistant";
    }

    public static void main(String[] args) throws Exception {
        System.out.println(banner());
        if (args.length == 0) return;
        boolean readOnly = "workspace-read".equals(args[0]);
        if (args.length < 3 || (!readOnly && !"workspace".equals(args[0]))) {
            throw new IllegalArgumentException("Usage: workspace|workspace-read <session-uuid> <prompt>");
        }
        var session = UUID.fromString(args[1]);
        var prompt = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
        var executor = new DockerSandboxExecutor(SandboxConfig.fromEnvironment(), new WorkspaceTools());
        var loop = new AgentLoop(LiteLlmGateway.fromEnvironment(), executor, 8);
        var readTools = Set.of("list_files", "read_file", "instructions", "list_skills", "load_skill");
        var tools = readOnly ? WorkspaceTools.TOOLS.stream()
                .filter(tool -> readTools.contains(tool.name())).toList() : WorkspaceTools.TOOLS;
        var history = loop.run(session, WorkspaceTools.GUIDANCE, List.of(new Message.User(prompt)), tools);
        if (Boolean.parseBoolean(System.getenv("BURMALDA_TRACE_TOOLS"))) {
            var json = new Gson();
            for (var message : history) {
                if (message instanceof Message.Assistant turn) {
                    for (var call : turn.calls()) System.err.println("tool call " + json.toJson(call));
                } else if (message instanceof Message.ToolResult result) {
                    System.err.println("tool result " + json.toJson(result));
                }
            }
        }
        System.out.println(((Message.Assistant) history.getLast()).text());
    }
}
