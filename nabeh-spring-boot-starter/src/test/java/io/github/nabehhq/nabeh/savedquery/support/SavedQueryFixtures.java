package io.github.nabehhq.nabeh.savedquery.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.SavedQuery;
import io.github.nabehhq.nabeh.savedquery.repository.SavedQueryRecord;

/**
 * Builders for saved-query tests. The default SQL is unique per favorite id so an accidental default save never trips
 * the per-creator unique hash index; tests that exercise dedupe pass the SQL explicitly.
 */
public final class SavedQueryFixtures {

    private SavedQueryFixtures() {
    }

    public static SavedQueryRecord record(String savedQueryId, @Nullable String tenantId, String actorId,
            Instant lastUsedAt) {
        return record(savedQueryId, tenantId, actorId, "query " + savedQueryId,
                "SELECT * FROM fixture WHERE id = '" + savedQueryId + "'", lastUsedAt);
    }

    /** Explicit SQL, default name — for dedupe and edit tests. */
    public static SavedQueryRecord withSql(String savedQueryId, @Nullable String tenantId, String actorId, String sql,
            Instant lastUsedAt) {
        return record(savedQueryId, tenantId, actorId, "query " + savedQueryId, sql, lastUsedAt);
    }

    public static SavedQueryRecord record(String savedQueryId, @Nullable String tenantId, String actorId, String name,
            String sql, Instant lastUsedAt) {
        SavedQuery query = new SavedQuery(savedQueryId, tenantId, actorId, name, sql, ReportFormat.CSV, lastUsedAt,
                lastUsedAt, lastUsedAt, null, null, null, null, null, null, false);
        return new SavedQueryRecord(query, sha256Hex(sql));
    }

    /** SHA-256 hex of the exact text, mirroring the service's {@code sql_hash}. */
    public static String sha256Hex(String sql) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(sql.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
