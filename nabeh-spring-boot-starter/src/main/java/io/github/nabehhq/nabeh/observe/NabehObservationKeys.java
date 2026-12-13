package io.github.nabehhq.nabeh.observe;

import java.util.Set;

/**
 * Allowlist of span attribute names. Unknown keys are dropped. Framework statement keys and Spring AI prompt or
 * completion keys are never on the list.
 */
public final class NabehObservationKeys {

    public static final String ASK = "nabeh.ask";
    public static final String STAGE = "nabeh.stage";
    public static final String MCP = "nabeh.mcp";
    public static final String REPORT = "nabeh.report";
    public static final String SCHEDULE = "nabeh.schedule";
    public static final String NOTIFICATION = "nabeh.notification";
    public static final String JDBC = "jdbc.query";
    public static final String CHAT_TITLE = "nabeh.chat.title";

    public static final String QUESTION = "nabeh.question";
    public static final String SQL = "nabeh.sql";
    public static final String ACTOR = "nabeh.actor";
    public static final String TENANT = "nabeh.tenant";

    public static final Set<String> OBSERVATION_METERS = Set.of(ASK, STAGE, MCP, REPORT, SCHEDULE, NOTIFICATION);

    private static final Set<String> NABEH = Set.of("stage", "attempt", "outcome", "cache", "fastMode", "dialect",
            "error", "rowCount", "model", "tool", "format", "origin", "channel", "eventType", "continuation",
            "continuation.action", "continuation.outcome", ACTOR, TENANT);

    /**
     * Spring MVC {@code http.server.requests} keys confirmed against Spring Framework 7.0.9. {@code http.url} is kept
     * only after its query string is removed.
     */
    private static final Set<String> HTTP = Set.of("method", "status", "outcome", "uri", "exception", "http.url");

    /**
     * Spring AI chat observation keys confirmed against Spring AI 2.0.1. Model, operation, and token usage only.
     */
    private static final Set<String> CHAT = Set.of("gen_ai.operation.name", "gen_ai.system", "gen_ai.request.model",
            "gen_ai.response.model", "gen_ai.usage.input_tokens", "gen_ai.usage.output_tokens",
            "gen_ai.usage.total_tokens", "gen_ai.usage.cache_creation.input_tokens",
            "gen_ai.usage.cache_read.input_tokens");

    private NabehObservationKeys() {
    }

    public static boolean appliesTo(String observationName) {
        if (observationName == null) {
            return false;
        }
        return observationName.startsWith("nabeh.") || "http.server.requests".equals(observationName)
                || JDBC.equals(observationName) || observationName.startsWith("gen_ai.")
                || observationName.startsWith("spring.ai.");
    }

    public static boolean jdbc(String observationName) {
        return JDBC.equals(observationName) || (observationName != null && observationName.startsWith("jdbc."));
    }

    public static boolean allowed(String key, boolean includeStatement) {
        if (key == null) {
            return false;
        }
        if (QUESTION.equals(key) || SQL.equals(key)) {
            return includeStatement;
        }
        return NABEH.contains(key) || HTTP.contains(key) || CHAT.contains(key);
    }

    public static String stripQuery(String key, String value) {
        if (value == null) {
            return null;
        }
        if (!"uri".equals(key) && !"http.url".equals(key)) {
            return value;
        }
        int query = value.indexOf('?');
        return query < 0 ? value : value.substring(0, query);
    }
}
