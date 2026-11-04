package com.qpixel.edi.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LocalEnvironmentTest {
    @TempDir Path directory;
    @Test void readsQuotedSecretsAndOverridesWithoutTruncatingBase64() throws Exception {
        Path root = directory.resolve("root.env");
        Path backend = directory.resolve("backend.env");
        Files.writeString(root, "# local config\nexport JWT_SECRET=\"abc123==\"\nDB_PASSWORD='with spaces'\nIGNORED\nOTHER=value # comment\n");
        Files.writeString(backend, "OTHER=override\n");
        var values = new LinkedHashMap<String, Object>();
        LocalEnvironment.read(root, values);
        LocalEnvironment.read(backend, values);
        LocalEnvironment.read(directory.resolve("missing.env"), values);
        assertEquals("abc123==", values.get("JWT_SECRET"));
        assertEquals("with spaces", values.get("DB_PASSWORD"));
        assertEquals("override", values.get("OTHER"));
        assertFalse(values.containsKey("IGNORED"));
    }
}
