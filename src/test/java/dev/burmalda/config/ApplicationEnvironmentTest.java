package dev.burmalda.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ApplicationEnvironmentTest {
    @TempDir Path directory;

    @Test
    void loadsUtf8QuotesAndWindowsPathsWithEnvironmentOverrides() throws Exception {
        Files.writeString(directory.resolve(".env"), """
                # Local settings
                BURMALDA_MAIN_MODEL="модель для проверки"
                BURMALDA_WORKSPACE="C:\\Users\\owner\\workspace"
                BURMALDA_DB_PASSWORD=local-test-value
                BURMALDA_GATEWAY_KEY=local-test-key
                """);

        var settings = ApplicationEnvironment.load(directory, Map.of(
                "BURMALDA_DB_PASSWORD", "environment-test-value", "BURMALDA_GATEWAY_KEY", ""));

        assertEquals("модель для проверки", settings.get("BURMALDA_MAIN_MODEL"));
        assertEquals("C:\\Users\\owner\\workspace", settings.get("BURMALDA_WORKSPACE"));
        assertEquals("environment-test-value", settings.get("BURMALDA_DB_PASSWORD"));
        assertEquals("", settings.get("BURMALDA_GATEWAY_KEY"));
    }

    @Test
    void missingDotenvUsesEnvironmentWithoutLoadingInfrastructureSecrets() throws Exception {
        Files.createDirectory(directory.resolve("infra"));
        Files.writeString(directory.resolve("infra/gateway.env"), "LITELLM_MASTER_KEY=private-test-value\n");

        assertEquals(Map.of("BURMALDA_MAIN_MODEL", "main"),
                ApplicationEnvironment.load(directory, Map.of("BURMALDA_MAIN_MODEL", "main")));
    }

    @Test
    void malformedFileFailsWithoutPrintingItsContents() throws Exception {
        Files.writeString(directory.resolve(".env"), "private-test-secret invalid syntax\n");

        var error = assertThrows(IllegalArgumentException.class,
                () -> ApplicationEnvironment.load(directory, Map.of()));

        assertFalse(error.toString().contains("private-test-secret"));
        assertNull(error.getCause());
    }
}
