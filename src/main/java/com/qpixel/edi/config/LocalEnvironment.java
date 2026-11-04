package com.qpixel.edi.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/** Loads local development settings without overriding process or Spring configuration. */
public class LocalEnvironment implements EnvironmentPostProcessor, Ordered {
    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> values = new LinkedHashMap<>();
        Path directory = Path.of("").toAbsolutePath();
        // Support launches from either the repository or the backend directory.
        if (Files.exists(directory.resolve("src/main/resources/application.properties"))) {
            read(directory.resolve("../.env").normalize(), values);
            read(directory.resolve(".env"), values);
        } else {
            read(directory.resolve(".env"), values);
            read(directory.resolve("edi/.env"), values);
        }
        environment.getPropertySources().addLast(new MapPropertySource("localDotenv", values));
    }

    static void read(Path path, Map<String, Object> values) {
        if (!Files.exists(path)) return;
        try {
            for (String raw : Files.readAllLines(path)) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.startsWith("export ")) line = line.substring(7).strip();
                int separator = line.indexOf('=');
                if (separator < 1) continue;
                String key = line.substring(0, separator).strip();
                if (!key.matches("[A-Za-z_][A-Za-z0-9_]*")) continue;
                String value = line.substring(separator + 1).strip();
                if (value.length() >= 2 && ((value.startsWith("\"") && value.endsWith("\""))
                        || (value.startsWith("'") && value.endsWith("'")))) {
                    value = value.substring(1, value.length() - 1);
                } else {
                    int comment = value.indexOf(" #");
                    if (comment >= 0) value = value.substring(0, comment).stripTrailing();
                }
                values.put(key, value);
            }
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read local environment file " + path, error);
        }
    }

    @Override public int getOrder() { return Ordered.LOWEST_PRECEDENCE; }
}
