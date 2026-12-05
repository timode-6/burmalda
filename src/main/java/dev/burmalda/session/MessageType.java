package dev.burmalda.session;

import dev.burmalda.contract.Message;

/** Stable database names and the Message records they represent. */
enum MessageType {
    USER("user", Message.User.class),
    ASSISTANT("assistant", Message.Assistant.class),
    TOOL("tool", Message.ToolResult.class);

    private final String databaseValue;
    private final Class<? extends Message> javaType;

    MessageType(String databaseValue, Class<? extends Message> javaType) {
        this.databaseValue = databaseValue;
        this.javaType = javaType;
    }

    String databaseValue() { return databaseValue; }
    Class<? extends Message> javaType() { return javaType; }

    static MessageType fromMessage(Message message) {
        for (var type : values()) {
            if (type.javaType.isInstance(message)) return type;
        }

        throw new IllegalArgumentException("Unsupported message type");
    }

    static MessageType fromDatabase(String value) {
        for (var type : values()) {
            if (type.databaseValue.equals(value)) return type;
        }

        throw new IllegalArgumentException("Unsupported stored message type");
    }
}
