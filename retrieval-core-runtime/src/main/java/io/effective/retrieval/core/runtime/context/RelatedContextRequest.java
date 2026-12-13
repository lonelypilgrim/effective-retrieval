package io.effective.retrieval.core.runtime.context;

import java.util.List;

/**
 * Feature 180 (FR-001…FR-008) — the validated request for {@code assemble_related_context}. {@code prompt}
 * is required (minLength 1). {@code intent} is the caller override ({@code null} → interpret from prompt).
 * All bounded controls carry the FR-003 defaults; {@code intent} outside {@code {understand, modify}} and
 * any LLM-related key are rejected at the boundary (the MCP/CLI surface), not here.
 *
 * <p>Insertion-ordered lists only; NO {@code Map.copyOf}/{@code HashSet} in any ordering path (FR-041).
 */
public record RelatedContextRequest(
        String prompt,
        List<String> seedArtifactIds,
        RelatedIntent intent,
        int maxArtifacts,
        int maxLinks,
        int maxEvidencePerArtifact,
        int maxResponseSize,
        int followUpHintLimit,
        int maxRelationshipPaths,
        boolean includeSourceSnippets,
        boolean includeRankExplanation,
        String detailLevel,
        List<String> allowedKinds,
        List<String> excludedKinds
) {
    public RelatedContextRequest {
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("prompt is required (minLength 1)");
        }
        seedArtifactIds = List.copyOf(seedArtifactIds == null ? List.of() : seedArtifactIds);
        allowedKinds = List.copyOf(allowedKinds == null ? List.of() : allowedKinds);
        excludedKinds = List.copyOf(excludedKinds == null ? List.of() : excludedKinds);
        detailLevel = detailLevel == null || detailLevel.isBlank() ? "standard" : detailLevel;
        maxArtifacts = clamp(maxArtifacts, 1, 100, 25);
        maxLinks = clamp(maxLinks, 0, 300, 60);
        maxEvidencePerArtifact = clamp(maxEvidencePerArtifact, 0, 10, 3);
        maxResponseSize = clamp(maxResponseSize, 4096, 131072, 32768);
        followUpHintLimit = clamp(followUpHintLimit, 0, 20, 8);
        maxRelationshipPaths = clamp(maxRelationshipPaths, 0, 20, 15);
    }

    /** A request from a bare prompt with all FR-003 defaults (the most common shape). */
    public static RelatedContextRequest of(String prompt) {
        return builder(prompt).build();
    }

    public static Builder builder(String prompt) {
        return new Builder(prompt);
    }

    private static int clamp(int value, int lo, int hi, int fallback) {
        if (value < lo || value > hi) {
            return Math.max(lo, Math.min(hi, value == 0 ? fallback : value));
        }
        return value;
    }

    /** A small fluent builder so tests and the surfaces construct requests with explicit overrides. */
    public static final class Builder {
        private final String prompt;
        private List<String> seedArtifactIds = List.of();
        private RelatedIntent intent;
        private int maxArtifacts = 25;
        private int maxLinks = 60;
        private int maxEvidencePerArtifact = 3;
        private int maxResponseSize = 32768;
        private int followUpHintLimit = 8;
        private int maxRelationshipPaths = 15;
        private boolean includeSourceSnippets = false;
        private boolean includeRankExplanation = true;
        private String detailLevel = "standard";
        private List<String> allowedKinds = List.of();
        private List<String> excludedKinds = List.of();

        private Builder(String prompt) {
            this.prompt = prompt;
        }

        public Builder seedArtifactIds(List<String> v) { this.seedArtifactIds = v; return this; }
        public Builder intent(RelatedIntent v) { this.intent = v; return this; }
        public Builder maxArtifacts(int v) { this.maxArtifacts = v; return this; }
        public Builder maxLinks(int v) { this.maxLinks = v; return this; }
        public Builder maxEvidencePerArtifact(int v) { this.maxEvidencePerArtifact = v; return this; }
        public Builder maxResponseSize(int v) { this.maxResponseSize = v; return this; }
        public Builder followUpHintLimit(int v) { this.followUpHintLimit = v; return this; }
        public Builder maxRelationshipPaths(int v) { this.maxRelationshipPaths = v; return this; }
        public Builder includeSourceSnippets(boolean v) { this.includeSourceSnippets = v; return this; }
        public Builder includeRankExplanation(boolean v) { this.includeRankExplanation = v; return this; }
        public Builder detailLevel(String v) { this.detailLevel = v; return this; }
        public Builder allowedKinds(List<String> v) { this.allowedKinds = v; return this; }
        public Builder excludedKinds(List<String> v) { this.excludedKinds = v; return this; }

        public RelatedContextRequest build() {
            return new RelatedContextRequest(prompt, seedArtifactIds, intent, maxArtifacts, maxLinks,
                    maxEvidencePerArtifact, maxResponseSize, followUpHintLimit, maxRelationshipPaths,
                    includeSourceSnippets, includeRankExplanation, detailLevel, allowedKinds, excludedKinds);
        }
    }
}
