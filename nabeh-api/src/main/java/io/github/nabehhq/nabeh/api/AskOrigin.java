package io.github.nabehhq.nabeh.api;

/**
 * Which entry point invoked {@link NabehService#ask}. Chosen by the server, never by the HTTP or MCP payload.
 */
public enum AskOrigin {
    /** {@code POST /api/ask} and the SSE stream. */
    REST,
    /** The MCP {@code ask} tool. */
    MCP,
    /** Direct {@code ask} calls, including tests and a report that re-plans through {@code ask}. */
    INTERNAL
}
