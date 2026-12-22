package io.github.nabehhq.nabeh.pipeline;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Resilient extractor for candidate SQL, explanations, and language hints from raw LLM responses. Gracefully handles
 * strict JSON, markdown-fenced SQL, or raw query text emitted by small local models.
 */
public class SqlCandidateExtractor {

    private static final Pattern SQL_FENCE_PATTERN = Pattern.compile("```(?:sql)?\\s*([\\s\\S]*?)\\s*```",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern JSON_FENCE_PATTERN = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```",
            Pattern.CASE_INSENSITIVE);

    private final JsonMapper jsonMapper;
    private final LanguagePacks languagePacks;

    public SqlCandidateExtractor() {
        this(LanguagePacks.loadDefault());
    }

    public SqlCandidateExtractor(LanguagePacks languagePacks) {
        this.jsonMapper = JsonMapper.builder().build();
        this.languagePacks = Objects.requireNonNull(languagePacks, "languagePacks must not be null");
    }

    public SqlCandidate extract(String rawOutput, String originalQuestion) {
        return extract(rawOutput, originalQuestion, null);
    }

    public SqlCandidate extract(String rawOutput, String originalQuestion, @Nullable String requestedLocale) {
        // Always determine language from the original question using pack script detection + validated locale
        // rather than trusting the model's detectedLanguage field, which may be unreliable.
        String language = languagePacks.detectLanguage(originalQuestion, requestedLocale);
        if (rawOutput == null || rawOutput.isBlank()) {
            return new SqlCandidate("", null, language);
        }

        String trimmed = rawOutput.trim();

        // 1. Try parsing JSON (direct or fenced in ```json)
        String potentialJson = trimmed;
        Matcher jsonFenceMatcher = JSON_FENCE_PATTERN.matcher(trimmed);
        if (jsonFenceMatcher.find()) {
            potentialJson = jsonFenceMatcher.group(1).trim();
        }

        if (potentialJson.startsWith("{") && potentialJson.endsWith("}")) {
            try {
                JsonNode root = jsonMapper.readTree(potentialJson);
                if (root.has("sql")) {
                    String sql = root.get("sql").asText("").trim();
                    String explanation = root.has("explanation") ? root.get("explanation").asText(null) : null;
                    return new SqlCandidate(cleanSql(sql), explanation, language);
                }
            } catch (Exception ignored) {
                // Fall through to regex-based extraction
            }
        }

        // 2. Try extracting from ```sql ... ``` fences
        Matcher sqlFenceMatcher = SQL_FENCE_PATTERN.matcher(trimmed);
        if (sqlFenceMatcher.find()) {
            String fencedSql = sqlFenceMatcher.group(1).trim();
            if (fencedSql.startsWith("{") && fencedSql.endsWith("}")) {
                try {
                    JsonNode root = jsonMapper.readTree(fencedSql);
                    if (root.has("sql")) {
                        return new SqlCandidate(cleanSql(root.get("sql").asText("")),
                                root.has("explanation") ? root.get("explanation").asText(null) : null, language);
                    }
                } catch (Exception ignored) {
                }
            }
            return new SqlCandidate(cleanSql(fencedSql), null, language);
        }

        // 3. Try finding plain SELECT or WITH
        String upper = trimmed.toUpperCase();
        int selectIdx = upper.indexOf("SELECT ");
        int withIdx = upper.indexOf("WITH ");
        int startIdx = -1;
        if (withIdx >= 0 && (selectIdx < 0 || withIdx < selectIdx)) {
            startIdx = withIdx;
        } else if (selectIdx >= 0) {
            startIdx = selectIdx;
        }

        if (startIdx >= 0) {
            String extracted = trimmed.substring(startIdx).trim();
            return new SqlCandidate(cleanSql(extracted), null, language);
        }

        return new SqlCandidate(cleanSql(trimmed), null, language);
    }

    private String cleanSql(String sql) {
        String s = sql.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        s = s.replace("\\\"", "\"");
        while (s.endsWith(";") || s.endsWith("`")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s;
    }
}
