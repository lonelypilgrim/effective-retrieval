package io.effective.retrieval.core.runtime.explain;

import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import java.util.List;
import java.util.Set;

/**
 * Feature 182 — the {@code explain_related} response: a thin presentation wrapper over reused traversal
 * output. {@code whyNot} is present IFF {@code paths} is empty (honest absence; never both populated,
 * never both empty). {@code evidencePacket} is the deduped {@code ev-<n>} table (OMITTED at
 * serialization time in {@code style=summary}). No new artifacts/links/extraction (RC-002).
 */
public record ProofTrace(
        String from,
        String to,
        String generationId,
        String freshness,
        String style,
        List<ProofPath> paths,
        WhyNot whyNot,
        List<EvidenceRecord> evidencePacket,
        boolean truncated,
        List<String> diagnostics,
        Set<String> allowedLinkTypes
) {
    public ProofTrace(String from, String to, String generationId, String freshness, String style,
                      List<ProofPath> paths, WhyNot whyNot, List<EvidenceRecord> evidencePacket,
                      boolean truncated, List<String> diagnostics) {
        this(from, to, generationId, freshness, style, paths, whyNot, evidencePacket, truncated,
                diagnostics, Set.of());
    }

    public ProofTrace {
        allowedLinkTypes = Set.copyOf(allowedLinkTypes);
        paths = List.copyOf(paths == null ? List.of() : paths);
        evidencePacket = List.copyOf(evidencePacket == null ? List.of() : evidencePacket);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }
}
