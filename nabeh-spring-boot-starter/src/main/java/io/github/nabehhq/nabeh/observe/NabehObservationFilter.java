package io.github.nabehhq.nabeh.observe;

import java.util.ArrayList;
import java.util.List;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;

/**
 * Keeps only approved keys on Nabeh observations and on the framework observations Nabeh depends on. JDBC observations
 * keep none. An HTTP URL or URI template loses its query string.
 */
public final class NabehObservationFilter implements ObservationFilter {

    private final boolean includeStatement;

    public NabehObservationFilter(boolean includeStatement) {
        this.includeStatement = includeStatement;
    }

    @Override
    public Observation.Context map(Observation.Context context) {
        String name = context.getName();
        if (!NabehObservationKeys.appliesTo(name)) {
            return context;
        }
        if (NabehObservationKeys.jdbc(name)) {
            removeAll(context, context.getLowCardinalityKeyValues(), true);
            removeAll(context, context.getHighCardinalityKeyValues(), false);
            return context;
        }
        retain(context, context.getLowCardinalityKeyValues(), true);
        retain(context, context.getHighCardinalityKeyValues(), false);
        return context;
    }

    private void removeAll(Observation.Context context, Iterable<KeyValue> values, boolean low) {
        List<String> keys = new ArrayList<>();
        for (KeyValue value : values) {
            keys.add(value.getKey());
        }
        for (String key : keys) {
            if (low) {
                context.removeLowCardinalityKeyValue(key);
            } else {
                context.removeHighCardinalityKeyValue(key);
            }
        }
    }

    private void retain(Observation.Context context, Iterable<KeyValue> values, boolean low) {
        List<KeyValue> snapshot = new ArrayList<>();
        for (KeyValue value : values) {
            snapshot.add(value);
        }
        for (KeyValue value : snapshot) {
            String key = value.getKey();
            if (!NabehObservationKeys.allowed(key, includeStatement)) {
                if (low) {
                    context.removeLowCardinalityKeyValue(key);
                } else {
                    context.removeHighCardinalityKeyValue(key);
                }
                continue;
            }
            String stripped = NabehObservationKeys.stripQuery(key, value.getValue());
            if (stripped != null && !stripped.equals(value.getValue())) {
                if (low) {
                    context.removeLowCardinalityKeyValue(key);
                    context.addLowCardinalityKeyValue(KeyValue.of(key, stripped));
                } else {
                    context.removeHighCardinalityKeyValue(key);
                    context.addHighCardinalityKeyValue(KeyValue.of(key, stripped));
                }
            }
        }
    }
}
