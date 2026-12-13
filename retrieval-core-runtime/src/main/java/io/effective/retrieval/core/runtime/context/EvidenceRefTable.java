package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.api.model.Evidence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 180 (FR-028/FR-029 / D7) — 180's OWN dedup ref-table (no drop-in 130 utility was located).
 *
 * <p>The same source location is stored once and referenced by a stable {@code ev-<n>} id. The dedup key is
 * {@code (producer, sourcePath, lineStart, lineEnd, reason, confidence)}; ids are assigned in
 * first-encounter order over a CANONICAL pass (so the same location → the same id for a given
 * input+generation, FR-029/FR-041). {@code snippet} is included only when {@code includeSourceSnippets=true}
 * (FR-030).
 */
public final class EvidenceRefTable {

    private final boolean includeSnippets;
    private final Map<String, String> idByKey = new LinkedHashMap<>();
    private final List<EvidenceRecord> records = new ArrayList<>();
    private int counter = 0;

    public EvidenceRefTable(boolean includeSnippets) {
        this.includeSnippets = includeSnippets;
    }

    /** Interns a source-evidence location for {@code artifactId}, returning its stable ref id. */
    public String intern(String artifactId, Evidence evidence) {
        if (evidence == null) {
            return null;
        }
        String key = key(evidence);
        String existing = idByKey.get(key);
        if (existing != null) {
            return existing;
        }
        String id = "ev-" + (++counter);
        idByKey.put(key, id);
        records.add(new EvidenceRecord(
                id,
                artifactId,
                evidence.sourcePath(),
                evidence.lineStart(),
                evidence.lineEnd(),
                evidence.reason(),
                evidence.confidence() == null ? null : evidence.confidence().name(),
                evidence.producer(),
                includeSnippets ? evidence.snippet() : null,
                evidence.precision() == null ? null : evidence.precision().name()));
        return id;
    }

    public List<EvidenceRecord> records() {
        return List.copyOf(records);
    }

    private static String key(Evidence e) {
        return String.join("\0",
                nz(e.producer()), nz(e.sourcePath()),
                String.valueOf(e.lineStart()), String.valueOf(e.lineEnd()),
                nz(e.reason()), e.confidence() == null ? "" : e.confidence().name(),
                // Feature 338 (FR-011): adding a component to this key can only SPLIT groups, never
                // merge them, and a split happens exactly where two items agree on everything else
                // while declaring different locality — the case where collapsing them would make one
                // item's precision a false claim about the other. So this can only remove a false
                // claim, never introduce one.
                e.precision() == null ? "" : e.precision().name());
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
