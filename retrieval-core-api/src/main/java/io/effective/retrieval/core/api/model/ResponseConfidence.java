package io.effective.retrieval.core.api.model;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Collections;

public record ResponseConfidence(
        Confidence highest,
        Confidence lowest,
        Map<String, Integer> countsByBand
) {
    public ResponseConfidence {
        countsByBand = copyCounts(countsByBand);
        if (countsByBand.isEmpty()) {
            highest = null;
            lowest = null;
        } else {
            if (highest == null || lowest == null) {
                throw new IllegalArgumentException("highest and lowest are required when counts are present");
            }
        }
    }

    public static ResponseConfidence neutral() {
        return new ResponseConfidence(null, null, Map.of());
    }

    private static Map<String, Integer> copyCounts(Map<String, Integer> counts) {
        if (counts == null || counts.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            String key = entry.getKey();
            Integer value = entry.getValue();
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("confidence band key is required");
            }
            if (value == null || value <= 0) {
                throw new IllegalArgumentException("confidence band counts must be positive");
            }
            copy.put(key.trim(), value);
        }
        return Collections.unmodifiableMap(copy);
    }
}
