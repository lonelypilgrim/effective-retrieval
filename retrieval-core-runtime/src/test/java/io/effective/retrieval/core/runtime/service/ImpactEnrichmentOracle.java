package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ImpactHop;
import java.util.Optional;
import java.util.function.Function;

/**
 * Feature 197 (T004, FR-003/FR-009) — the FROZEN impact-enrichment oracle: a faithful transcription
 * of the PRE-197 {@code RetrievalService.enrichImpactHop} (plain {@code artifactSearch.getById},
 * NO legacy db.table resolve, NO snapshot fallback; exact both-miss
 * {@code kind="unknown"/name=artifactId/sourceLocation=null} bytes), taking the getById function as
 * a constructor seam (181/196 pattern; test scope only).
 *
 * <p>DO NOT modernize this class — a parity mismatch means the production inversion is wrong (or a
 * pinned documented divergence), never that the oracle needs updating.
 */
final class ImpactEnrichmentOracle {

    private final Function<String, Optional<Artifact>> getById;

    ImpactEnrichmentOracle(Function<String, Optional<Artifact>> getById) {
        this.getById = getById;
    }

    ImpactHop enrich(ImpactHop hop) {
        Optional<Artifact> artifact = getById.apply(hop.artifactId());
        if (artifact.isEmpty()) {
            return new ImpactHop(hop.artifactId(), "unknown", hop.artifactId(), hop.hopDistance(),
                    hop.linkType(), null, hop.confidence());
        }
        Artifact value = artifact.get();
        return new ImpactHop(hop.artifactId(), value.kind(), value.name(), hop.hopDistance(), hop.linkType(),
                value.sourceLocation(), hop.confidence());
    }
}
