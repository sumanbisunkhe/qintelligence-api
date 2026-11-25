package com.qpixel.edi.workspace;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/scanner-pairing")
public class ScannerPairingController {
    public record TokenInput(@NotBlank @Size(min = 32, max = 512) String token) {}
    public record Status(boolean configured) {}
    public record Credential(String token) {}
    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final ScanSettingsController settings;
    private final SecretKeySpec encryptionKey;
    private final SecureRandom random = new SecureRandom();

    public ScannerPairingController(JdbcTemplate jdbc, AuditService audit, ScanSettingsController settings, SecretKeySpec jwtKey) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.settings = settings;
        this.encryptionKey = new SecretKeySpec(sign(jwtKey.getEncoded(), "qscan/scanner-token-encryption/v1"), "AES");
    }

    @GetMapping
    public Status status() {
        return new Status(storedToken() != null);
    }

    @PutMapping
    @Transactional
    public Status save(@Valid @RequestBody TokenInput input) {
        String token = input.token().strip();
        if (token.length() < 32)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a scanner token with at least 32 characters.");
        jdbc.update("UPDATE scan_settings SET pairing_token=? WHERE id=1", encrypt(token));
        audit.record("SCANNER_PAIRING_SAVED", "scan-settings", Map.of());
        return new Status(true);
    }

    @DeleteMapping
    @Transactional
    public Status clear() {
        jdbc.update("UPDATE scan_settings SET pairing_token=NULL WHERE id=1");
        audit.record("SCANNER_PAIRING_REMOVED", "scan-settings", Map.of());
        return new Status(false);
    }

    @PostMapping("/reveal")
    public ResponseEntity<Credential> reveal() {
        String stored = storedToken();
        if (stored == null)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No scanner token is saved.");
        String token = new String(decrypt(stored), StandardCharsets.UTF_8);
        audit.record("SCANNER_PAIRING_REVEALED", "scan-settings", Map.of());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Credential(token));
    }

    @PostMapping("/credential")
    public ResponseEntity<Credential> credential(@RequestParam(required = false) UUID captureId,
                                                 @RequestParam(defaultValue = "false") boolean inbox) {
        var mode = settings.get().mode();
        if (mode != ScanSettingsController.Mode.PROMPTED && mode != ScanSettingsController.Mode.BOTH)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Prompted scanning is disabled in Settings.");
        String stored = storedToken();
        if (stored == null)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Ask an administrator to configure scanner pairing in Settings.");
        String action = captureId != null ? "ack:" + captureId : inbox ? "inbox" : "scan";
        String payload = "v1." + Instant.now().plusSeconds(60).getEpochSecond() + "." + action + "." + UUID.randomUUID();
        String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(sign(decrypt(stored), payload));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Credential(payload + "." + signature));
    }

    private String storedToken() {
        return jdbc.queryForObject("SELECT pairing_token FROM scan_settings WHERE id=1", String.class);
    }

    private String encrypt(String token) {
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, nonce, token.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(java.nio.ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array());
    }

    private byte[] decrypt(String stored) {
        byte[] bytes = Base64.getDecoder().decode(stored);
        return crypt(Cipher.DECRYPT_MODE, java.util.Arrays.copyOf(bytes, 12), java.util.Arrays.copyOfRange(bytes, 12, bytes.length));
    }

    private byte[] crypt(int mode, byte[] nonce, byte[] value) {
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, encryptionKey, new GCMParameterSpec(128, nonce));
            return cipher.doFinal(value);
        } catch (GeneralSecurityException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Scanner token is unavailable. Ask an administrator to save it again.", e);
        }
    }

    private static byte[] sign(byte[] key, String value) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Scanner credential signing is unavailable", e);
        }
    }
}
