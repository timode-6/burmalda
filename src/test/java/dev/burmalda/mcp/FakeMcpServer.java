package dev.burmalda.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Separate JVM exercising real stdin/stdout framing without Docker or network access. */
public final class FakeMcpServer {
    public static void main(String[] args) throws Exception {
        var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        if ("hang".equals(args[0])) { Thread.sleep(10000); return; }
        String[] steps = {"initialize", "notifications/initialized", "tools/list", "tools/list", "tools/call"};
        for (int step = 0; step < steps.length; step++) {
            var msg = JsonParser.parseString(input.readLine()).getAsJsonObject();
            if (!steps[step].equals(msg.get("method").getAsString())) throw new AssertionError();
            if (step == 1) {
                if (msg.has("id")) throw new AssertionError();
                continue;
            }
            var reply = new JsonObject();
            reply.addProperty("jsonrpc", "2.0");
            reply.add("id", msg.get("id"));
            var result = new JsonObject();
            switch (step) {
                case 0 -> {
                    result.addProperty("protocolVersion", "2025-06-18");
                    result.add("capabilities", JsonParser.parseString("{\"tools\":{}}"));
                }
                case 2 -> {
                    System.out.println("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/message\",\"params\":{}}");
                    result.add("tools", new JsonArray());
                    result.addProperty("nextCursor", "next");
                }
                case 3 -> {
                    if (!"next".equals(msg.getAsJsonObject("params").get("cursor").getAsString())) throw new AssertionError();
                    result.add("tools", JsonParser.parseString("[{\"name\":\"list_commits\",\"inputSchema\":{\"type\":\"object\"}}]"));
                }
                case 4 -> {
                    if (!"list_commits".equals(msg.getAsJsonObject("params").get("name").getAsString())) throw new AssertionError();
                    if (!"demo".equals(msg.getAsJsonObject("params").getAsJsonObject("arguments").get("repo").getAsString()))
                        throw new AssertionError();
                    if ("wrong-id".equals(args[0])) reply.addProperty("id", 100);
                    var item = new JsonObject();
                    item.addProperty("type", "text");
                    item.addProperty("text", "[{\"sha\":\"" + "a".repeat(40) + "\"}]");
                    var content = new JsonArray();
                    content.add(item);
                    result.add("content", content);
                    result.addProperty("isError", "error".equals(args[0]));
                }
                default -> throw new AssertionError();
            }
            reply.add("result", result);
            System.out.println(reply);
        }
    }
}
