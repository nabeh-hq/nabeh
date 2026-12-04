package io.github.nabehhq.nabeh.api;

/**
 * Thrown when a question is rejected before pipeline execution. {@code QUESTION_REJECTED} covers empty, blank, or
 * over-long questions. {@link #MUTATIVE_INTENT} covers questions that ask to change stored data.
 */
public class QuestionRejectedException extends NabehException {

    public static final String MUTATIVE_INTENT = "MUTATIVE_INTENT";

    public static final String MUTATIVE_INTENT_MESSAGE = "This system only supports read-only queries. "
            + "Data modification requests (delete, update, insert, etc.) are not allowed.";

    private final int length;
    private final int maxLength;

    public QuestionRejectedException(String message) {
        this(message, -1, -1);
    }

    public QuestionRejectedException(String message, int length, int maxLength) {
        super("QUESTION_REJECTED", message);
        this.length = length;
        this.maxLength = maxLength;
    }

    public QuestionRejectedException(String message, String errorCode) {
        super(errorCode, message);
        this.length = -1;
        this.maxLength = -1;
    }

    public QuestionRejectedException(String message, Throwable cause) {
        super("QUESTION_REJECTED", message, cause);
        this.length = -1;
        this.maxLength = -1;
    }

    public int getLength() {
        return length;
    }

    public int getMaxLength() {
        return maxLength;
    }
}
