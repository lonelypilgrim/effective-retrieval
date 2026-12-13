package io.effective.retrieval.index.lucene;

import java.util.List;

/**
 * Feature 515 (FR-004) — one token near miss from {@link LuceneArtifactSearch#resolveSymbolTokenNearMisses}:
 * an indexed artifact whose name's identifier pieces all occur in the requested name.
 *
 * <p>Lives beside {@link NearMissCandidate} for the same reason (its home note): core-runtime depends on
 * this module, never the reverse.
 *
 * @param name        the stored display name, never the lowercased index term
 * @param artifactId  the artifact id, so a follow-up needs no second resolve
 * @param extraTokens the requested name's pieces this name lacks, in written order, each once; empty when
 *                    the pieces are the same (another order or other separators)
 * @since 515
 */
public record TokenNearMissCandidate(String name, String artifactId, List<String> extraTokens) {
    public TokenNearMissCandidate {
        extraTokens = extraTokens == null ? List.of() : List.copyOf(extraTokens);
    }
}
