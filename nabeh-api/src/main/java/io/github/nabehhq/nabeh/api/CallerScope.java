package io.github.nabehhq.nabeh.api;

import java.util.Objects;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Server-side identity scope representing the caller actor and optional tenant.
 *
 * @param actorId
 *            unique identifier of the authenticated caller (e.g. username, sub, or "anonymous")
 * @param tenantId
 *            optional tenant identifier in multi-tenant deployments
 */
@NullMarked
public record CallerScope(String actorId, @Nullable String tenantId) {

    public static final CallerScope HOST = new CallerScope("host", null);
    public static final CallerScope ANONYMOUS = new CallerScope("anonymous", null);

    public CallerScope {
        Objects.requireNonNull(actorId, "actorId must not be null");
        if (actorId.isBlank()) {
            throw new IllegalArgumentException("actorId must not be blank");
        }
    }

    public CallerScope(String actorId) {
        this(actorId, null);
    }

    /**
     * Compute a composite partition key combining tenant and actor.
     */
    public String partitionKey() {
        if (tenantId != null && !tenantId.isBlank()) {
            return tenantId.trim() + ":" + actorId.trim();
        }
        return actorId.trim();
    }
}
