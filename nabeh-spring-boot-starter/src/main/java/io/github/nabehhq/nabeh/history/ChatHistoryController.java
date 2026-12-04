package io.github.nabehhq.nabeh.history;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;
import io.github.nabehhq.nabeh.history.ChatHistoryException.Kind;
import io.github.nabehhq.nabeh.history.ChatRecords.ChatHeader;
import io.github.nabehhq.nabeh.history.ChatRecords.ChatList;
import io.github.nabehhq.nabeh.history.ChatRecords.StoredTurn;
import io.github.nabehhq.nabeh.history.ChatRecords.Transcript;
import io.github.nabehhq.nabeh.pipeline.StoredCursorSnapshot;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Caller-scoped chat list, transcript, continue, and delete. {@code /capabilities} is declared before
 * {@code /{conversationId}}.
 */
@RestController
@RequestMapping("${nabeh.web.path:/nabeh}/api/chats")
public class ChatHistoryController {

    private final NabehChatHistory history;
    private final NabehCallerResolver callerResolver;
    private final NabehProperties properties;
    private final JsonMapper json = JsonMapper.builder().build();

    public ChatHistoryController(NabehChatHistory history, NabehCallerResolver callerResolver,
            NabehProperties properties) {
        this.history = history;
        this.callerResolver = callerResolver;
        this.properties = properties;
    }

    @GetMapping("/capabilities")
    public Map<String, Object> capabilities() {
        return Map.of("enabled", true, "memoryEnabled", properties.getMemory().isEnabled());
    }

    @GetMapping
    public ChatList list(@RequestParam(defaultValue = "30") int limit,
            @RequestParam(required = false) @Nullable String cursor, @RequestParam(required = false) @Nullable String q,
            HttpServletRequest request) {
        requireAuthenticated(request);
        if (q != null && q.length() > 200) {
            throw new ChatHistoryException(Kind.BAD_REQUEST, "q is longer than 200 characters");
        }
        return history.store().list(caller(request), bound(limit, 30), cursor, q);
    }

    @GetMapping("/{conversationId}")
    public Map<String, Object> transcript(@PathVariable String conversationId,
            @RequestParam(defaultValue = "50") int limit, @RequestParam(required = false) @Nullable String before,
            HttpServletRequest request) {
        requireAuthenticated(request);
        Transcript page = history.store().transcript(caller(request), conversationId, bound(limit, 50), before);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("chat", header(page.chat()));
        body.put("messages", page.messages().stream().map(this::message).toList());
        body.put("olderMessageId", page.olderMessageId());
        return body;
    }

    @PatchMapping("/{conversationId}")
    public ResponseEntity<Void> patch(@PathVariable String conversationId, @RequestBody PatchBody body,
            HttpServletRequest request) {
        requireAuthenticated(request);
        history.store().patch(caller(request), conversationId, body.title(), body.pinned());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{conversationId}/continue")
    public ResponseEntity<Void> continueChat(@PathVariable String conversationId,
            @RequestBody(required = false) @Nullable ContinueBody body, HttpServletRequest request) {
        requireAuthenticated(request);
        boolean restore = body != null && Boolean.TRUE.equals(body.restore());
        history.continueChat(caller(request), conversationId, restore);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{conversationId}/clear-context")
    public ResponseEntity<Void> clearContext(@PathVariable String conversationId, HttpServletRequest request) {
        requireAuthenticated(request);
        history.clearContext(caller(request), conversationId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{conversationId}")
    public ResponseEntity<Void> delete(@PathVariable String conversationId, HttpServletRequest request) {
        requireAuthenticated(request);
        if (!history.delete(caller(request), conversationId)) {
            throw new ChatHistoryException(Kind.NOT_FOUND, "Chat not found");
        }
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(ChatHistoryException.class)
    public ResponseEntity<ProblemDetail> handle(ChatHistoryException ex) {
        HttpStatus status = switch (ex.kind()) {
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case BAD_REQUEST -> HttpStatus.BAD_REQUEST;
            case MEMORY_CLEAR_FAILED -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, ex.getMessage());
        problem.setTitle(ex.kind().name());
        return ResponseEntity.status(status).body(problem);
    }

    @ExceptionHandler(UnauthenticatedException.class)
    public ResponseEntity<ProblemDetail> unauthenticated(UnauthenticatedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "Authentication is required");
        problem.setTitle(ex.getErrorCode());
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(problem);
    }

    private void requireAuthenticated(HttpServletRequest request) {
        if (CallerScope.ANONYMOUS.equals(callerResolver.resolveCaller(request))) {
            throw new UnauthenticatedException("Chat history requires an authenticated caller");
        }
    }

    private CallerScope caller(HttpServletRequest request) {
        return callerResolver.resolveCaller(request);
    }

    private static int bound(int limit, int fallback) {
        if (limit < 1 || limit > 100) {
            throw new ChatHistoryException(Kind.BAD_REQUEST, "limit must be 1..100");
        }
        return limit == 0 ? fallback : limit;
    }

    private Map<String, Object> header(ChatHeader chat) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("conversationId", chat.conversationId());
        body.put("title", chat.title());
        body.put("pinned", chat.pinned());
        body.put("contextClearedAt", chat.contextClearedAt());
        body.put("createdAt", chat.createdAt());
        body.put("updatedAt", chat.updatedAt());
        return body;
    }

    private Map<String, Object> message(StoredTurn turn) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messageId", turn.messageId());
        body.put("question", turn.question());
        body.put("outcome", turn.outcome());
        body.put("sql", turn.sql());
        body.put("explanation", turn.explanation());
        body.put("answer", turn.answer());
        body.put("errorCode", turn.errorCode());
        body.put("errorMessage", turn.errorMessage());
        body.put("rowCount", turn.rowCount());
        body.put("previewTruncated", turn.previewTruncated());
        body.put("createdAt", turn.createdAt());
        List<Object> columns = List.of();
        List<Object> rows = List.of();
        if (turn.previewJson() != null && !turn.previewJson().isBlank()) {
            JsonNode node = json.readTree(turn.previewJson());
            columns = json.treeToValue(node.path("columns"),
                    json.getTypeFactory().constructCollectionType(List.class, Map.class));
            rows = json.treeToValue(node.path("rows"),
                    json.getTypeFactory().constructCollectionType(List.class, Map.class));
        }
        body.put("columns", columns == null ? List.of() : columns);
        body.put("rows", rows == null ? List.of() : rows);
        body.put("continuation", turn.continuation());
        Object pagination = null;
        Object totalRowCount = null;
        Object language = null;
        if (turn.paginationJson() != null && !turn.paginationJson().isBlank()) {
            try {
                StoredCursorSnapshot snapshot = json.readValue(turn.paginationJson(), StoredCursorSnapshot.class);
                pagination = snapshot.toPublicPageMap();
                totalRowCount = snapshot.totalRowCount();
                language = snapshot.language();
            } catch (Exception ignored) {
                // Unreadable snapshot: transcript falls back to the stored preview without pagination chrome.
            }
        }
        body.put("pagination", pagination);
        body.put("totalRowCount", totalRowCount);
        body.put("language", language);
        return body;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PatchBody(@Nullable String title, @Nullable Boolean pinned) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ContinueBody(@Nullable Boolean restore) {
    }

}
