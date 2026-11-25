package com.qpixel.edi.workspace;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/scan-settings")
public class ScanSettingsController {
    public enum Mode { AUTOMATIC, PROMPTED, BOTH, DISABLED }
    public record Settings(@NotNull Mode mode) {}

    private final JdbcTemplate jdbc;
    private final AuditService audit;

    public ScanSettingsController(JdbcTemplate jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @GetMapping
    public Settings get() {
        return new Settings(readMode(false));
    }

    @PutMapping
    @Transactional
    public Settings update(@Valid @RequestBody Settings settings) {
        jdbc.update("UPDATE scan_settings SET mode=? WHERE id=1", settings.mode().name());
        audit.record("SCAN_MODE_UPDATED", "scan-settings", java.util.Map.of("mode", settings.mode()));
        return settings;
    }

    void requireMode(Mode expected) {
        Mode mode = readMode(true);
        if (mode != expected && mode != Mode.BOTH)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This scanning mode is disabled in Settings.");
    }

    private Mode readMode(boolean lock) {
        return Mode.valueOf(jdbc.queryForObject("SELECT mode FROM scan_settings WHERE id=1"
                + (lock ? " FOR SHARE" : ""), String.class));
    }
}
