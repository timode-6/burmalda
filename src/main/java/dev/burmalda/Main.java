package dev.burmalda;

import com.google.gson.Gson;
import dev.burmalda.channel.CliChannel;
import dev.burmalda.channel.TelegramChannel;
import dev.burmalda.config.ApplicationEnvironment;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway.ToolDefinition;
import dev.burmalda.contract.SessionService;
import dev.burmalda.engine.AgentLoop;
import dev.burmalda.engine.LiteLlmGateway;
import dev.burmalda.sandbox.DockerSandboxExecutor;
import dev.burmalda.sandbox.SandboxConfig;
import dev.burmalda.session.DefaultSessionService;
import dev.burmalda.session.PostgresSessionStore;
import dev.burmalda.session.PostgresTaskStore;
import dev.burmalda.session.PostgresTelegramStore;
import dev.burmalda.session.PostgresReminderStore;
import dev.burmalda.reminder.Reminder;
import dev.burmalda.reminder.ReminderService;
import dev.burmalda.reminder.ReminderTools;
import dev.burmalda.workspace.WorkspaceTools;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Clock;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import java.util.concurrent.ExecutionException;

public final class Main {
    private static final Set<String> READ_TOOLS =
            Set.of("list_files", "read_file", "instructions", "list_skills", "load_skill");

    private Main() {}

    public static String banner() {
        return "бурмалда — personal AI assistant";
    }

    public static void main(String[] args)
            throws IOException, SQLException, ExecutionException, InterruptedException {
        var output = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
        output.println(banner());

        String mode = args.length == 0 ? "" : args[0];
        boolean workspaceMode = "workspace".equals(mode) || "workspace-read".equals(mode);

        int promptStart = workspaceMode ? 1 : 0;

        var environment = ApplicationEnvironment.load();
        String gatewayKey = environment.get("BURMALDA_GATEWAY_KEY");

        if (gatewayKey == null || gatewayKey.isBlank()) {
            throw new IllegalArgumentException("Set BURMALDA_GATEWAY_KEY to an application virtual key");
        }

        List<ToolDefinition> tools = List.of();
        String instructions = "";
        if (workspaceMode) {
            tools = WorkspaceTools.TOOLS;
            instructions = WorkspaceTools.GUIDANCE;
        }

        if ("workspace-read".equals(mode)) {
            tools = tools.stream().filter(tool -> READ_TOOLS.contains(tool.name())).toList();
        }

        var executor = new DockerSandboxExecutor(SandboxConfig.fromEnvironment(), new WorkspaceTools());
        var store = PostgresSessionStore.fromEnvironment();

        var pollInterval = Duration.ofMillis(Long.parseLong(environment.getOrDefault("BURMALDA_QUEUE_POLL_MS", "500")));
        var telegramSettings = TelegramChannel.settingsFromEnvironment(environment);
        var recipient = telegramSettings.map(settings -> new Reminder.Target(settings.botId(), settings.ownerId()));
        var reminders = new ReminderService(new PostgresReminderStore(store), recipient,
                ZoneId.of(environment.getOrDefault("BURMALDA_TIMEZONE", "Europe/Minsk")), Clock.systemUTC(), pollInterval);
        var reminderTools = new ReminderTools(executor, reminders);
        tools = Stream.concat(tools.stream(), reminderTools.definitions().stream()).toList();
        instructions += "\n" + ReminderTools.GUIDANCE;
        var loop = new AgentLoop(LiteLlmGateway.fromEnvironment(), reminderTools, 8);
        try (reminders; var service = new DefaultSessionService(store, new PostgresTaskStore(store), loop, instructions, tools, pollInterval)) {
            reminders.start();
            if (args.length == promptStart) {
                var input = new InputStreamReader(System.in, StandardCharsets.UTF_8);
                var errors = new PrintWriter(new OutputStreamWriter(System.err, StandardCharsets.UTF_8), true);
                var telegram = telegramSettings.map(settings ->
                        new TelegramChannel(service, new PostgresTelegramStore(store), settings, errors));
                telegram.ifPresent(TelegramChannel::start);
                try {
                    new CliChannel(service, input, output).run();
                } finally {
                    telegram.ifPresent(TelegramChannel::close);
                }
                return;
            }
            var session = service.activeSession();
            output.println("Session: " + session);

            boolean trace = Boolean.parseBoolean(environment.get("BURMALDA_TRACE_TOOLS"));
            int previousSize = trace ? store.loadHistory(session).size() : 0;

            String prompt = String.join(" ", Arrays.copyOfRange(args, promptStart, args.length));
            String reply = service.submit(session, SessionService.Channel.CLI,
                    new Message.User(prompt)).toCompletableFuture().get();

            if (trace) {
                var history = store.loadHistory(session);

                var errors = new PrintWriter(new OutputStreamWriter(System.err, StandardCharsets.UTF_8), true);
                traceTools(history.subList(previousSize, history.size()), errors);
            }
            output.println(reply);
        }
    }

    private static void traceTools(List<Message> history, PrintWriter output) {
        var json = new Gson();
        for (var message : history) {
            if (message instanceof Message.Assistant turn) {
                for (var call : turn.calls()) output.println("tool call " + json.toJson(call));
            } else if (message instanceof Message.ToolResult result) {
                output.println("tool result " + json.toJson(result));
            }
        }
    }
}
