package dev.burmalda.channel;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.SessionService;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Reader;
import java.io.Writer;
import java.util.Objects;
import java.util.concurrent.ExecutionException;

/** Terminal adapter. The shared service owns history, model calls and turn ordering. */
public final class CliChannel {
    private final SessionService service;
    private final BufferedReader input;
    private final PrintWriter output;

    public CliChannel(SessionService service, Reader input, Writer output) {
        this.service = Objects.requireNonNull(service, "service");
        this.input = new BufferedReader(Objects.requireNonNull(input, "input"));
        this.output = new PrintWriter(Objects.requireNonNull(output, "output"), true);
    }

    public void run() throws IOException, InterruptedException {
        var session = service.activeSession();
        output.println("бурмалда · сессия " + session);

        showHelp();

        while (true) {
            output.print("вы> ");
            output.flush();

            String line = input.readLine();

            if (line == null) {
                output.println();
                return;
            }

            if (line.isBlank()) continue;

            switch (line.strip()) {
                case "/exit" -> { return; }
                case "/help" -> showHelp();
                case "/session" -> output.println("Сессия: " + session);
                default -> {
                    try {
                        String reply = service.submit(session, SessionService.Channel.CLI,
                                new Message.User(line)).toCompletableFuture().get();
                        output.println("бурмалда> " + reply);
                    } catch (ExecutionException ignored) {
                        // SQL/model errors can contain private text; the terminal gets a generic failure.
                        output.println("бурмалда: не удалось обработать сообщение. Попробуйте ещё раз.");
                    }
                }

            }
        }
    }

    private void showHelp() {
        output.println("/help — команды, /session — текущая сессия, /exit — выход");
    }
}
