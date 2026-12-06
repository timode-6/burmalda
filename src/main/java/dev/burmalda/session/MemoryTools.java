package dev.burmalda.session;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway.ToolDefinition;
import dev.burmalda.contract.ToolCall;
import dev.burmalda.contract.ToolExecutor;
import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

public record MemoryTools(PostgresSessionStore store, EmbeddingGateway embeddings, ToolExecutor delegate)
        implements ToolExecutor {
    private static ToolDefinition tool(String name, String description, String field) {
        return new ToolDefinition(name, description, """
                {"type":"object","properties":{"%s":{"type":"string"}},"required":["%s"],"additionalProperties":false}
                """.formatted(field, field).strip());
    }

    private static final ToolDefinition REMEMBER = tool("remember", "Save one owner fact (max 512 characters).", "fact");
    private static final ToolDefinition RECALL = tool("recall", "Find up to three similar saved facts with IDs.", "query");
    private static final ToolDefinition FORGET = tool("forget", "Delete one saved fact by its recalled UUID.", "id");

    public List<ToolDefinition> definitions(boolean readOnly) {
        return readOnly ? List.of(RECALL) : List.of(REMEMBER, RECALL, FORGET);
    }

    @Override public Message.ToolResult execute(UUID session, ToolCall call) throws InterruptedException {
        try {
            String result = switch (call.name()) {
                case "remember" -> remember(argument(call, "fact"));
                case "recall" -> recall(argument(call, "query"));
                case "forget" -> forget(UUID.fromString(argument(call, "id")));
                default -> null;
            };
            return result == null ? delegate.execute(session, call) : call.result(true, result);
        } catch (SQLException failure) {
            return call.result(false, "Memory database unavailable or schema incompatible");
        } catch (IOException failure) {
            return call.result(false, failure.getMessage());
        } catch (IllegalArgumentException | com.google.gson.JsonParseException invalid) {
            return call.result(false, "Invalid memory tool arguments");
        }
    }

    private static String argument(ToolCall call, String field) {
        if (call.argumentsJson().length() > 4096) throw new IllegalArgumentException();
        var parsed = JsonParser.parseString(call.argumentsJson());
        if (!parsed.isJsonObject()) throw new IllegalArgumentException();
        var object = parsed.getAsJsonObject();
        var value = object.get(field);
        if (object.size() != 1 || value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException();
        String text = value.getAsString().strip();
        if (text.isEmpty() || text.length() > 512 || text.indexOf(0) >= 0) throw new IllegalArgumentException();
        return text;
    }

    private String remember(String fact) throws IOException, InterruptedException, SQLException {
        String vector = embeddings.vector(fact);
        try (var connection = store.connect(); var query = connection.prepareStatement("""
                INSERT INTO memories (id, fact, model, embedding) VALUES (?, ?, ?, ?::memory_ext.vector)
                ON CONFLICT (model, fact) DO UPDATE SET embedding = EXCLUDED.embedding RETURNING id
                """)) {
            query.setObject(1, UUID.randomUUID());
            query.setString(2, fact);
            query.setString(3, embeddings.model());
            query.setString(4, vector);
            try (var rows = query.executeQuery()) {
                rows.next();
                return rows.getString(1);
            }
        }
    }

    private String recall(String text) throws IOException, InterruptedException, SQLException {
        String vector = embeddings.vector(text);
        try (var connection = store.connect(); var query = connection.prepareStatement("""
                SELECT id, fact FROM memories WHERE model = ?
                  AND memory_ext.vector_dims(embedding) = memory_ext.vector_dims(?::memory_ext.vector)
                ORDER BY embedding OPERATOR(memory_ext.<=>) ?::memory_ext.vector, id LIMIT 3
                """)) {
            query.setString(1, embeddings.model());
            query.setString(2, vector);
            query.setString(3, vector);
            var results = new JsonArray();
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    var item = new JsonObject();
                    item.addProperty("id", rows.getString(1));
                    item.addProperty("fact", rows.getString(2));
                    results.add(item);
                }
            }
            return results.toString();
        }
    }

    private String forget(UUID id) throws SQLException {
        try (var connection = store.connect(); var query = connection.prepareStatement("DELETE FROM memories WHERE id = ?")) {
            query.setObject(1, id);
            return query.executeUpdate() == 1 ? "Forgotten" : "No such memory";
        }
    }
}
