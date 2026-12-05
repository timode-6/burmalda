package dev.burmalda.config;

import io.github.cdimascio.dotenv.Dotenv;
import io.github.cdimascio.dotenv.DotenvException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Local application settings; process environment takes precedence over .env. */
public final class ApplicationEnvironment {
    private ApplicationEnvironment() {}

    public static Map<String, String> load() {
        return load(Path.of("."), System.getenv());
    }

    static Map<String, String> load(Path directory, Map<String, String> environment) {
        var settings = new HashMap<String, String>();
        try {
            var dotenv = Dotenv.configure().directory(directory.toAbsolutePath().toString())
                    .ignoreIfMissing().load();
            for (var entry : dotenv.entries(Dotenv.Filter.DECLARED_IN_ENV_FILE)) {
                settings.put(entry.getKey(), entry.getValue());
            }
        } catch (DotenvException ignored) {
            // Parser errors can include the source line, which may contain a secret.
            throw new IllegalArgumentException("Cannot read .env; check its access permissions and KEY=value syntax");
        }
        settings.putAll(environment);
        return Map.copyOf(settings);
    }
}
