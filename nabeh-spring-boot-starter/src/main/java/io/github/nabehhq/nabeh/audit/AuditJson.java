package io.github.nabehhq.nabeh.audit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.Stage;
import tools.jackson.databind.json.JsonMapper;

final class AuditJson {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private AuditJson() {
    }

    static @Nullable String warnings(List<String> warnings) {
        if (warnings == null || warnings.isEmpty()) {
            return null;
        }
        return JSON.writeValueAsString(List.copyOf(warnings));
    }

    static @Nullable String timings(Map<Stage, Long> timings) {
        if (timings == null || timings.isEmpty()) {
            return null;
        }
        Map<String, Long> named = new LinkedHashMap<>();
        for (Map.Entry<Stage, Long> entry : timings.entrySet()) {
            named.put(entry.getKey().name(), entry.getValue());
        }
        return JSON.writeValueAsString(named);
    }
}
