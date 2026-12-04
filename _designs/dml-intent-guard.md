# DML Intent Guard

## Overview

The DML Intent Guard prevents mutative natural-language queries (DELETE, UPDATE, INSERT, DROP, etc.) from reaching the LLM pipeline by detecting them early, before any model calls or semaphore acquisition. This avoids misleading fallback behavior and enforces read-only operation by design.

## Goals

- Reject mutative intent in English and Arabic before Stage 1 (INTERPRET)
- Allow opt-out via configuration
- Support user-supplied extra trigger phrases
- Distinguish mutative rejections from other question rejections with a specific error code

## Architecture

```mermaid
flowchart TD
    A["AskRequest arrives"] --> B["Stage 0: Cache Check"]
    B --> C["Stage 0.5: DML Intent Guard"]
    C -->|"clean read intent"| D["Concurrency acquire"]
    C -->|"mutative intent detected"| E["throw QuestionRejectedException\ncode: MUTATIVE_INTENT"]
    D --> F["Stage 1: INTERPRET → PLAN → GENERATE → VALIDATE → EXECUTE → ANSWER"]
```

## Components

### `DmlIntentGuard` (nabeh-core)

- Location: `io.github.nabehhq.nabeh.core.guard.DmlIntentGuard`
- Loads every verb, preamble, and noun from `nabeh/dml-intent-lexicon.yaml` (override with `nabeh.guard.lexicon`)
- Normalizes case, Arabic alef/hamza/ta-marbuta forms, and diacritics, then matches whole tokens
- Strips leading preambles from that file (`please`, `just`, `kindly`, `من فضلك`, …)
- Treats `english-mutative-verbs` (including `clear`) as mutative on their own
- Treats `english-ambiguous-verbs` (`set`, `change`, `add`, `create`, …) as mutative only when a data-object noun follows and a read-intent noun does not
- Matches Arabic verbs as the first whole token after preambles, so `سجلات` does not match `سجل` and `غير مدفوع` is not treated as an imperative
- Supports extra phrases from configuration, including Arabic, using Unicode letter boundaries
- Returns `DmlIntentResult(mutative, matchedPhrase)`

### Configuration (`Guard` properties class)

- Prefix: `nabeh.guard`
- `dml-intent-check-enabled` (default: `true`) - master switch
- `lexicon` (default: `classpath:nabeh/dml-intent-lexicon.yaml`) - word lists
- `dml-intent-extra-phrases` (default: `[]`) - additional trigger phrases

### Integration (`DefaultNabehService`)

The guard executes after cache check and before semaphore acquisition. On detection:
- Emits `StageEvent.failed(Stage.INTERPRET, ...)` for observability
- Throws `QuestionRejectedException` with code `MUTATIVE_INTENT`

### Exception (`QuestionRejectedException`)

Extended to support custom error codes via `QuestionRejectedException(String message, String errorCode)`. Allows API/MCP layers to distinguish `MUTATIVE_INTENT` from `QUESTION_REJECTED`.

## Bilingual Support

Arabic triggers live in the lexicon (`احذف`, `امسح`, `عدّل`, `غيّر`, `أضف`, `أنشئ`, …). Hamza and diacritic variants fold to the same token before matching.

## Security Considerations

- Read-only enforcement is fail-safe (enabled by default)
- Runs before any external LLM calls or expensive processing
- Does not hold concurrency permits for rejected mutative requests
- Cache hits are still served even if phrasing might be mutative (cache takes precedence)

## Testing

- `DmlIntentGuardTest` covers English/Arabic detection, hamza folding, whole-token Arabic matching, preamble stripping, `clear`, ambiguous read verbs, and a replacement lexicon file
- `DefaultNabehServiceTest` covers rejection before the model call, the disabled switch, cache hits, and a custom lexicon path
- `NabehChatControllerTest` covers the `MUTATIVE_INTENT` REST and SSE messages, and keeps the length message for `QUESTION_REJECTED`
