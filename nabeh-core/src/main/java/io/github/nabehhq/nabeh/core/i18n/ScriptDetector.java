package io.github.nabehhq.nabeh.core.i18n;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Pure Unicode-range script detector built from loaded {@link LanguagePack} metadata.
 * <p>
 * Follows the v0.8 detection rule: if exactly one non-default pack's script block matches the text, that pack's tag is
 * returned; otherwise {@code null} is returned so callers fall back to the validated request/default locale.
 */
@NullMarked
public final class ScriptDetector {

    private final String defaultTag;
    private final Map<String, List<LanguagePack.UnicodeRange>> blocksByTag;

    public ScriptDetector(String defaultTag, Collection<LanguagePack> packs) {
        this.defaultTag = Objects.requireNonNull(defaultTag, "defaultTag must not be null");
        Map<String, List<LanguagePack.UnicodeRange>> map = new LinkedHashMap<>();
        for (LanguagePack pack : packs) {
            if (!pack.unicodeBlocks().isEmpty()) {
                map.put(pack.tag(), pack.unicodeBlocks());
            }
        }
        this.blocksByTag = Map.copyOf(map);
    }

    /**
     * Returns the matched tag when strictly one non-default script matches {@code text}; returns {@code null} for no
     * non-default matches or mixed-script text.
     */
    public @Nullable String detectSingleNonDefaultScript(@Nullable String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String matched = null;
        for (Map.Entry<String, List<LanguagePack.UnicodeRange>> entry : blocksByTag.entrySet()) {
            String tag = entry.getKey();
            if (tag.equalsIgnoreCase(defaultTag)) {
                continue;
            }
            if (matchesAny(text, entry.getValue())) {
                if (matched != null) {
                    // Mixed scripts: do not short-circuit
                    return null;
                }
                matched = tag;
            }
        }
        return matched;
    }

    /** Returns {@code true} if {@code text} contains any code point in a non-default pack's script blocks. */
    public boolean containsNonDefaultScript(@Nullable String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        for (Map.Entry<String, List<LanguagePack.UnicodeRange>> entry : blocksByTag.entrySet()) {
            if (!entry.getKey().equalsIgnoreCase(defaultTag) && matchesAny(text, entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    /** Returns {@code true} if {@code text} contains any code point belonging to {@code tag}'s declared script. */
    public boolean containsScript(String tag, @Nullable String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        List<LanguagePack.UnicodeRange> ranges = blocksByTag.get(tag);
        if (ranges == null || ranges.isEmpty()) {
            return false;
        }
        return matchesAny(text, ranges);
    }

    private static boolean matchesAny(String text, List<LanguagePack.UnicodeRange> ranges) {
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            for (LanguagePack.UnicodeRange range : ranges) {
                if (range.contains(cp)) {
                    return true;
                }
            }
            i += Character.charCount(cp);
        }
        return false;
    }
}
