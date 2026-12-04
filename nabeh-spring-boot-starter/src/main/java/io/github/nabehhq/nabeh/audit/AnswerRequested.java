package io.github.nabehhq.nabeh.audit;

public enum AnswerRequested {
    TRUE, FALSE,
    /** {@code synthesizeAnswer} was omitted, so {@code nabeh.answer.enabled} applies. */
    DEFAULT
}
