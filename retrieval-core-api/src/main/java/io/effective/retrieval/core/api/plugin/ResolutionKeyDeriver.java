package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.Set;

/**
 * Feature 163 (FR-002/RISK-3): the plugin-supplied seam that derives, for a single artifact, the set
 * of OPAQUE resolution keys whose cardinality that artifact's PRESENCE contributes to — the same keys
 * a {@code BOUNDED_RELINK_SAFE} link extractor records per file via
 * {@link LinkContext#recordResolutionKeys(String, Set)}.
 *
 * <p>This is how the resolution-aware closure stays COMPLETE while remaining plugin-first: core derives
 * a change set's affected keys by applying this deriver to the changed file's PRIOR (cached) artifacts
 * and its FRESH artifacts, then unions the reverse index's emitters of those keys into the closure. The
 * key STRINGS are opaque to core; the plugin mints them with the SAME normalization its link extractor
 * uses, so a captured key byte-matches a derived key (the RISK-3 parity guarantee).
 *
 * <p>The deriver MUST be pure and deterministic. An artifact that contributes no resolution key (e.g. a
 * field, or any artifact of another plugin's kind) returns an empty set.
 */
@FunctionalInterface
public interface ResolutionKeyDeriver {

    /** The opaque resolution keys {@code artifact}'s presence contributes cardinality to (never null). */
    Set<String> keysAffectedBy(Artifact artifact);
}
