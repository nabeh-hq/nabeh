package io.github.nabehhq.nabeh.core.continuation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.InvalidCursorException;

/**
 * Encodes and decodes opaque {@code v1} capability cursor tokens and derives caller-isolated {@code scopeKey} hashes.
 * <p>
 * Format: {@code v1.<base64url(cursorId|offset|limit)>}. Zero SQL or schema tokens appear in the client token.
 */
public final class CursorTokenCodec {

    private static final String PREFIX = "v1.";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();

    public record DecodedCursor(String cursorId, int offset, int limit) {
    }

    private CursorTokenCodec() {
    }

    /**
     * Generates a 128-bit cryptographically random URL-safe cursor identifier (22 characters).
     */
    public static String generateCursorId() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return URL_ENCODER.encodeToString(bytes);
    }

    /**
     * Computes a deterministic 64-character lowercase hex SHA-256 scope key binding tenant and actor identity.
     */
    public static String scopeKey(CallerScope scope) {
        Objects.requireNonNull(scope, "scope must not be null");
        String tenant = scope.tenantId() == null ? "" : scope.tenantId().trim();
        String actor = scope.actorId().trim();
        byte[] raw = (tenant + "\0" + actor).getBytes(StandardCharsets.UTF_8);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String encode(String cursorId, int offset, int limit) {
        Objects.requireNonNull(cursorId, "cursorId must not be null");
        if (cursorId.isBlank() || cursorId.contains("|")) {
            throw new IllegalArgumentException("Invalid cursorId");
        }
        if (offset < 0 || limit <= 0) {
            throw new IllegalArgumentException("Invalid pagination coordinates: offset=" + offset + ", limit=" + limit);
        }
        String payload = cursorId + "|" + offset + "|" + limit;
        return PREFIX + URL_ENCODER.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    public static DecodedCursor decode(@Nullable String token) {
        if (token == null || token.isBlank() || !token.startsWith(PREFIX)) {
            throw new InvalidCursorException("Pagination cursor is missing or unsupported");
        }
        String encoded = token.substring(PREFIX.length());
        if (encoded.isEmpty() || encoded.length() > 256) {
            throw new InvalidCursorException("Pagination cursor payload is invalid");
        }
        String decoded;
        try {
            decoded = new String(URL_DECODER.decode(encoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            throw new InvalidCursorException("Pagination cursor is malformed");
        }
        String[] parts = decoded.split("\\|", -1);
        if (parts.length != 3 || parts[0].isBlank() || parts[0].length() > 64) {
            throw new InvalidCursorException("Pagination cursor structure is invalid");
        }
        int offset;
        int limit;
        try {
            offset = Integer.parseInt(parts[1]);
            limit = Integer.parseInt(parts[2]);
        } catch (NumberFormatException ex) {
            throw new InvalidCursorException("Pagination cursor coordinates are invalid");
        }
        if (offset < 0 || limit <= 0) {
            throw new InvalidCursorException("Pagination cursor coordinates out of range");
        }
        return new DecodedCursor(parts[0], offset, limit);
    }
}
