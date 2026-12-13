package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.ContentMatchEvidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.SourceLocation;
import java.util.List;

/**
 * Feature 127: extended to carry {@code kind}, {@code module}, {@code moduleSource}, and
 * {@code location} from the stored Lucene document so they survive through {@link LuceneArtifactSearch#rank}
 * onto the final {@link io.effective.retrieval.core.api.model.RankedResult}.
 */
record SearchPhaseResult(
        String artifactId,
        String name,
        String qualifiedName,
        MatchPhase phase,
        double normalizedScore,
        List<String> matchedFields,
        String sourceLocation,
        boolean evidenceAvailable,
        String explanation,
        Confidence confidence,
        List<String> matchedTokens,
        // Feature 127: new fields from stored document
        String kind,
        String module,
        ModuleSource moduleSource,
        SourceLocation location,
        // Feature 146: relationship evidence for a CONTENT match (defines/references + matched value);
        // null for every non-CONTENT phase and for a CONTENT match that is not a table token.
        ContentMatchEvidence contentMatch,
        // Feature 296: the 290 role classifier value from stored attr.role; null when absent.
        String role
) {
    SearchPhaseResult {
        qualifiedName = qualifiedName == null ? "" : qualifiedName;
        matchedFields = List.copyOf(matchedFields == null ? List.of() : matchedFields);
        sourceLocation = sourceLocation == null ? "" : sourceLocation;
        evidenceAvailable = evidenceAvailable && !sourceLocation.isBlank();
        confidence = confidence == null ? Confidence.HEURISTIC : confidence;
        matchedTokens = List.copyOf(matchedTokens == null ? List.of() : matchedTokens);
        // kind/module/moduleSource/location/contentMatch/role may be null
    }

    /** Feature 146: copies all fields changing only {@code contentMatch} (set by contentMatches()). */
    SearchPhaseResult withContentMatch(ContentMatchEvidence newContentMatch) {
        return new SearchPhaseResult(artifactId, name, qualifiedName, phase, normalizedScore, matchedFields,
                sourceLocation, evidenceAvailable, explanation, confidence, matchedTokens,
                kind, module, moduleSource, location, newContentMatch, role);
    }
}
