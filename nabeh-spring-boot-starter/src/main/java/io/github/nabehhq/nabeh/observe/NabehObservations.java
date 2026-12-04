package io.github.nabehhq.nabeh.observe;

import java.util.Locale;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.Stage;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

/**
 * Observation helpers. A missing registry is the no-op registry, which records nothing.
 */
public final class NabehObservations {

    private NabehObservations() {
    }

    public static ObservationRegistry registry(@Nullable ObservationRegistry registry) {
        return registry == null ? ObservationRegistry.NOOP : registry;
    }

    public static StageSpan stage(ObservationRegistry registry, Stage stage, int attempt) {
        Observation observation = Observation.createNotStarted(NabehObservationKeys.STAGE, registry(registry))
                .contextualName(NabehObservationKeys.STAGE + "." + stage.name().toLowerCase(Locale.ROOT))
                .lowCardinalityKeyValue("stage", stage.name())
                .lowCardinalityKeyValue("attempt", Integer.toString(attempt)).start();
        return new StageSpan(observation);
    }

    public static void statement(Observation observation, String key, @Nullable String value, boolean include,
            int maxLength) {
        if (!include || value == null) {
            return;
        }
        observation.highCardinalityKeyValue(key, NabehTextRedaction.truncate(value, maxLength));
    }

    public static void actor(Observation observation, @Nullable String actorId, @Nullable String tenantId) {
        if (actorId != null && !actorId.isBlank()) {
            observation.highCardinalityKeyValue(NabehObservationKeys.ACTOR, actorId);
        }
        if (tenantId != null && !tenantId.isBlank()) {
            observation.highCardinalityKeyValue(NabehObservationKeys.TENANT, tenantId);
        }
    }

    public static Observation start(ObservationRegistry registry, String name, @Nullable NabehSpanLink link) {
        Observation observation = Observation.createNotStarted(name, registry(registry));
        if (link != null) {
            observation.getContext().put(NabehSpanLink.class, link);
        }
        return observation.start();
    }

    /**
     * One stage execution. {@link #stop()} is idempotent so a repair can close the failed attempt and a surrounding
     * {@code finally} can close the last one.
     */
    public static final class StageSpan {
        private final Observation observation;
        private boolean stopped;

        StageSpan(Observation observation) {
            this.observation = observation;
        }

        public Observation observation() {
            return observation;
        }

        public Observation.Scope open() {
            return observation.openScope();
        }

        public void sql(@Nullable String sql, boolean include, int maxLength) {
            statement(observation, NabehObservationKeys.SQL, sql, include, maxLength);
        }

        public void rowCount(int rows) {
            observation.highCardinalityKeyValue("rowCount", Integer.toString(rows));
        }

        public void errorClass(String simpleName) {
            observation.lowCardinalityKeyValue("error", simpleName);
        }

        public void fail(Throwable error) {
            if (stopped) {
                return;
            }
            errorClass(error.getClass().getSimpleName());
            observation.error(error);
            stop();
        }

        public void stop() {
            if (stopped) {
                return;
            }
            stopped = true;
            observation.stop();
        }
    }
}
