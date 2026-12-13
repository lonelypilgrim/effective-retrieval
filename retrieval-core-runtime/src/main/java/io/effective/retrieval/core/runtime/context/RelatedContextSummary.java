package io.effective.retrieval.core.runtime.context;

import java.util.List;
import java.util.StringJoiner;

/**
 * Feature 180 (FR-034) — the deterministic, rule-generated, packet-derived summary string. NO LLM. Composed
 * purely from the canonically-ordered packet (intent + counts + top resources), so it is byte-stable for a
 * given input+generation. {@code summary.llm} is always null and {@code llmDiagnostics} always empty.
 */
public final class RelatedContextSummary {

    private RelatedContextSummary() {
    }

    public static Summary build(String interpretedIntent, List<RankedResource> resources,
                                List<RelationshipPath> paths, List<EvidenceRecord> evidence) {
        StringBuilder sb = counts(interpretedIntent, resources.size(), paths.size(), evidence.size());
        if (!resources.isEmpty()) {
            StringJoiner top = new StringJoiner(", ", " Top: ", ".");
            int limit = Math.min(3, resources.size());
            for (int i = 0; i < limit; i++) {
                RankedResource r = resources.get(i);
                top.add(r.name() + " (" + r.kind() + ")");
            }
            sb.append(top.toString());
        }
        return Summary.ofDeterministic(sb.toString());
    }

    static Summary compact(String interpretedIntent, int resources, int paths, int evidence) {
        return Summary.ofDeterministic(counts(interpretedIntent, resources, paths, evidence).toString());
    }

    private static StringBuilder counts(String interpretedIntent, int resources, int paths, int evidence) {
        StringBuilder sb = new StringBuilder();
        sb.append("Intent ").append(interpretedIntent).append(": ")
                .append(resources).append(" related resource")
                .append(resources == 1 ? "" : "s")
                .append(", ").append(paths).append(" relationship path")
                .append(paths == 1 ? "" : "s")
                .append(", ").append(evidence).append(" evidence record")
                .append(evidence == 1 ? "" : "s").append(".");
        return sb;
    }
}
