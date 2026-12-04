package io.github.nabehhq.nabeh.web;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.github.nabehhq.nabeh.api.AskOrigin;
import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerKeys;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.CursorExpiredException;
import io.github.nabehhq.nabeh.api.ExecutionTimeoutException;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.InvalidCursorException;
import io.github.nabehhq.nabeh.api.InvalidSqlException;
import io.github.nabehhq.nabeh.api.LlmUnavailableException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.api.PaginationBudgetExceededException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.QuestionRejectedException;
import io.github.nabehhq.nabeh.api.ResultTooLargeException;
import io.github.nabehhq.nabeh.api.TooManyConcurrentQueriesException;
import io.github.nabehhq.nabeh.api.TooManyRowsException;
import io.github.nabehhq.nabeh.core.executor.JdbcQueryCancellation;
import io.github.nabehhq.nabeh.core.feedback.FeedbackEntry;
import io.github.nabehhq.nabeh.core.feedback.FeedbackRating;
import io.github.nabehhq.nabeh.core.feedback.NabehFeedbackRepository;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.history.ChatHistorySignals;
import io.github.nabehhq.nabeh.pipeline.CachedSqlEviction;
import io.github.nabehhq.nabeh.pipeline.ContinuationService;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import jakarta.servlet.http.HttpServletRequest;

/**
 * REST and SSE controller serving the Nabeh Text-to-SQL API and sanitized schema metadata.
 */
@RestController
@RequestMapping("${nabeh.web.path:/nabeh}/api")
public class NabehChatController {

    private static final Logger log = LoggerFactory.getLogger(NabehChatController.class);

    private final NabehService nabehService;
    private final SemanticModel semanticModel;
    private final @Nullable NabehFeedbackRepository feedbackRepository;
    private final @Nullable NabehConversationMemory conversationMemory;
    private final @Nullable CachedSqlEviction cacheEviction;
    private final @Nullable ContinuationService continuationService;
    private final NabehCallerResolver callerResolver;
    private final ExecutorService taskExecutor;
    private final ObservationRegistry observationRegistry;
    private final SanitizedSchemaFactory schemaFactory = new SanitizedSchemaFactory();

    public NabehChatController(NabehService nabehService, SemanticModel semanticModel) {
        this(nabehService, semanticModel, null, null, new DefaultNabehCallerResolver(true), null);
    }

    public NabehChatController(NabehService nabehService, SemanticModel semanticModel,
            @Nullable NabehFeedbackRepository feedbackRepository,
            @Nullable NabehConversationMemory conversationMemory) {
        this(nabehService, semanticModel, feedbackRepository, conversationMemory, new DefaultNabehCallerResolver(true),
                null);
    }

    public NabehChatController(NabehService nabehService, SemanticModel semanticModel,
            @Nullable NabehFeedbackRepository feedbackRepository, @Nullable NabehConversationMemory conversationMemory,
            NabehCallerResolver callerResolver) {
        this(nabehService, semanticModel, feedbackRepository, conversationMemory, callerResolver, null);
    }

    public NabehChatController(NabehService nabehService, SemanticModel semanticModel,
            @Nullable NabehFeedbackRepository feedbackRepository, @Nullable NabehConversationMemory conversationMemory,
            NabehCallerResolver callerResolver, @Nullable ExecutorService taskExecutor) {
        this(nabehService, semanticModel, feedbackRepository, conversationMemory, callerResolver, taskExecutor, null,
                null);
    }

    public NabehChatController(NabehService nabehService, SemanticModel semanticModel,
            @Nullable NabehFeedbackRepository feedbackRepository, @Nullable NabehConversationMemory conversationMemory,
            NabehCallerResolver callerResolver, @Nullable ExecutorService taskExecutor,
            @Nullable CachedSqlEviction cacheEviction, @Nullable ObservationRegistry observationRegistry) {
        this(nabehService, semanticModel, feedbackRepository, conversationMemory, callerResolver, taskExecutor,
                cacheEviction, observationRegistry, null);
    }

    public NabehChatController(NabehService nabehService, SemanticModel semanticModel,
            @Nullable NabehFeedbackRepository feedbackRepository, @Nullable NabehConversationMemory conversationMemory,
            NabehCallerResolver callerResolver, @Nullable ExecutorService taskExecutor,
            @Nullable CachedSqlEviction cacheEviction, @Nullable ObservationRegistry observationRegistry,
            @Nullable ContinuationService continuationService) {
        this.nabehService = Objects.requireNonNull(nabehService, "nabehService must not be null");
        this.semanticModel = Objects.requireNonNull(semanticModel, "semanticModel must not be null");
        this.feedbackRepository = feedbackRepository;
        this.conversationMemory = conversationMemory;
        this.cacheEviction = cacheEviction;
        this.continuationService = continuationService;
        this.callerResolver = Objects.requireNonNull(callerResolver, "callerResolver must not be null");
        this.taskExecutor = taskExecutor != null ? taskExecutor : Executors.newVirtualThreadPerTaskExecutor();
        this.observationRegistry = observationRegistry != null ? observationRegistry : ObservationRegistry.NOOP;
    }

    private static Runnable inObservation(@Nullable Observation parent, Runnable task) {
        if (parent == null) {
            return task;
        }
        return () -> {
            try (Observation.Scope ignored = parent.openScope()) {
                task.run();
            }
        };
    }

    private static <T> ResponseEntity<T> withHistory(ResponseEntity<T> response) {
        String header = ChatHistorySignals.consume();
        if (header == null) {
            return response;
        }
        return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
                .header(ChatHistorySignals.HEADER, header).body(response.getBody());
    }

    private static void sendHistory(SseEmitter emitter) {
        String header = ChatHistorySignals.consume();
        if (header == null) {
            return;
        }
        try {
            emitter.send(SseEmitter.event().name("chat-history").data(Map.of("status", header)));
        } catch (IOException ex) {
            log.debug("SSE client disconnected before chat-history: {}", ex.getMessage());
        }
    }

    @PostMapping(path = "/ask", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<QueryResult> ask(@RequestBody AskHttpRequest requestBody, HttpServletRequest servletRequest) {
        CallerScope scope = callerResolver.resolveCaller(servletRequest);
        AskRequest request = requestBody.toAskRequest();
        QueryResult result = nabehService.ask(request, scope, event -> {
        }, QueryCancellation.noop(), AskOrigin.REST);
        return withHistory(ResponseEntity.ok(result));
    }

    @PostMapping(path = "/ask/page", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<QueryResult> askPage(@RequestBody PageHttpRequest requestBody,
            HttpServletRequest servletRequest) {
        CallerScope scope = callerResolver.resolveCaller(servletRequest);
        QueryResult result = nabehService.fetchPage(requestBody.toPageRequest(), scope, event -> {
        }, QueryCancellation.noop(), AskOrigin.REST);
        return ResponseEntity.ok(result);
    }

    @PostMapping(path = "/ask/stream", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestBody AskHttpRequest requestBody, HttpServletRequest servletRequest) {
        // Authenticate synchronously before accepting the stream connection
        CallerScope scope = callerResolver.resolveCaller(servletRequest);
        AskRequest request = requestBody.toAskRequest();

        JdbcQueryCancellation cancellation = new JdbcQueryCancellation();
        SseEmitter emitter = new SseEmitter(300_000L); // 5 minute timeout

        emitter.onTimeout(() -> {
            cancellation.cancel();
            emitter.complete();
        });
        emitter.onError(e -> {
            cancellation.cancel();
            emitter.complete();
        });

        Observation parent = observationRegistry.getCurrentObservation();
        taskExecutor.submit(inObservation(parent, () -> {
            try {
                QueryResult result = nabehService.ask(request, scope, stageEvent -> {
                    try {
                        emitter.send(SseEmitter.event().name("stage").data(stageEvent));
                    } catch (IOException e) {
                        log.debug("SSE client disconnected while streaming stage: {}", e.getMessage());
                        cancellation.cancel();
                    }
                }, cancellation, AskOrigin.REST);

                emitter.send(SseEmitter.event().name("result").data(result));
                sendHistory(emitter);
                emitter.complete();
            } catch (Exception e) {
                try {
                    String errorCode = e instanceof ResultTooLargeException ? "TOO_MANY_ROWS"
                            : e instanceof NabehException ne ? ne.getErrorCode() : "INTERNAL_ERROR";
                    String safeMessage = e instanceof NabehException ? "Query processing failed"
                            : "An unexpected error occurred";
                    if (e instanceof GuardRejectedException) {
                        safeMessage = "The generated query violated security policies";
                    } else if (e instanceof InvalidSqlException) {
                        safeMessage = "The generated SQL could not be executed";
                    } else if (e instanceof TooManyRowsException) {
                        safeMessage = "The query produced more rows than permitted";
                    } else if (e instanceof TooManyConcurrentQueriesException) {
                        safeMessage = "The system is currently handling the maximum number of concurrent queries";
                    } else if (e instanceof ExecutionTimeoutException) {
                        safeMessage = "The query execution timed out";
                    } else if (e instanceof LlmUnavailableException) {
                        safeMessage = "The AI language model service is currently unavailable";
                    } else if (e instanceof InvalidCursorException) {
                        safeMessage = "The pagination cursor is invalid";
                    } else if (e instanceof CursorExpiredException) {
                        safeMessage = "The pagination cursor has expired";
                    } else if (e instanceof PaginationBudgetExceededException) {
                        safeMessage = "Maximum pagination requests reached";
                    } else if (e instanceof QuestionRejectedException qre) {
                        if (QuestionRejectedException.MUTATIVE_INTENT.equals(qre.getErrorCode())) {
                            safeMessage = QuestionRejectedException.MUTATIVE_INTENT_MESSAGE;
                        } else {
                            safeMessage = "The question exceeds the maximum permitted length";
                        }
                    }
                    emitter.send(SseEmitter.event().name("error")
                            .data(Map.of("code", errorCode, "title", errorCode, "message", safeMessage)));
                } catch (IOException ignored) {
                } finally {
                    sendHistory(emitter);
                    emitter.complete();
                }
            }
        }));

        return emitter;
    }

    @GetMapping(path = "/schema", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SanitizedSchemaResponse> schema(HttpServletRequest servletRequest) {
        callerResolver.resolveCaller(servletRequest);
        return ResponseEntity.ok(schemaFactory.build(semanticModel));
    }

    @PostMapping(path = "/feedback", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> submitFeedback(@RequestBody FeedbackRequest request,
            HttpServletRequest servletRequest) {
        CallerScope scope = callerResolver.resolveCaller(servletRequest);

        if (feedbackRepository == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("status", "disabled", "message", "Feedback collection is disabled"));
        }

        FeedbackRating rating;
        try {
            rating = FeedbackRating.valueOf(request.rating().trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("status", "error", "message", "Invalid rating. Must be POSITIVE or NEGATIVE."));
        }

        String comment = request.userComment();
        if (comment == null) {
            comment = request.correction();
        }

        FeedbackEntry entry = new FeedbackEntry(null, scope.actorId(), request.question(), request.sql(), rating,
                comment);
        feedbackRepository.save(entry);
        if (rating == FeedbackRating.NEGATIVE && cacheEviction != null && request.sql() != null
                && !request.sql().isBlank()) {
            cacheEviction.evictCachedSql(scope, request.question(), request.sql());
        }

        return ResponseEntity.ok(Map.of("status", "recorded", "rating", rating.name()));
    }

    @DeleteMapping(path = "/memory/{conversationId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> clearMemory(@PathVariable("conversationId") String conversationId,
            HttpServletRequest servletRequest) {
        CallerScope scope = callerResolver.resolveCaller(servletRequest);
        if (continuationService != null) {
            continuationService.clearConversation(scope, conversationId);
        }
        if (conversationMemory != null) {
            String conversationKey = CallerKeys.conversation(scope, conversationId);
            conversationMemory.clear(conversationKey);
            return ResponseEntity.ok(Map.of("status", "cleared", "conversationId", conversationId));
        }
        return ResponseEntity.ok(Map.of("status", "disabled"));
    }
}
