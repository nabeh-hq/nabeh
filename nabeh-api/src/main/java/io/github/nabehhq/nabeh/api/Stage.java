package io.github.nabehhq.nabeh.api;

/**
 * Lifecycle stages of the Nabeh Text-to-SQL pipeline.
 */
public enum Stage {
    INTERPRET, PLAN, GENERATE, VALIDATE, EXPLAIN, EXECUTE, ANSWER
}
