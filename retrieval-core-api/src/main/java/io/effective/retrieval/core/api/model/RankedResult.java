package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Feature 127: widened to carry {@link #kind()}, {@link #module()}, {@link #moduleSource()}, and
 * {@link #location()} alongside the existing fields. Populated from the Lucene stored document at
 * search time; null on in-memory paths (handled by {@code toPayload}).
 *
 * <p>{@link #withRank(int)} copies ALL fields (including the new ones) changing only rank — use this
 * instead of the full constructor at re-rank copy sites to avoid field-drop bugs.
 */
public record RankedResult(
        String id,
        String artifactId,
        String name,
        String qualifiedName,
        MatchPhase matchPhase,
        int rank,
        double score,
        List<String> matchedFields,
        String sourceLocation,
        boolean evidenceAvailable,
        String explanation,
        Confidence confidence,
        List<String> matchedTokens,
        // Feature 127: new output-oriented fields
        String kind,
        String module,
        ModuleSource moduleSource,
        SourceLocation location,
        // Feature 146: relationship evidence for a MatchPhase.CONTENT match on a structured entity
        // (defines-table vs references-table + the matched value). null ⇒ no content-match evidence.
        ContentMatchEvidence contentMatch,
        // Feature 296: the 290 config.property role classifier value (message-bundle / sql-statement /
        // runtime-config). null when absent or non-config.property rows.
        String role,
        // Feature 297: bounded child rows when collapseMembers rolls matched members under a type.
        // Empty by default; children never carry their own members (single-level nesting).
        List<RankedResult> members,
        // Feature 297: count of matched members NOT attached when over the cap; >0 is the truncation marker.
        int omittedMemberCount,
        // Feature 299: the artifact id of the subject whose subject-seeded graph expansion injected this
        // row; null for lexical rows and for graph rows not reached via a subject seed. Serialized
        // omit-when-null so default-off / non-seed responses are byte-identical (mirrors 296 `role`).
        String seedSubjectId
) {
    public RankedResult {
        id = required(id, "id");
        artifactId = required(artifactId, "artifactId");
        name = name == null || name.isBlank() ? artifactId : name.trim();
        qualifiedName = qualifiedName == null ? "" : qualifiedName.trim();
        matchPhase = java.util.Objects.requireNonNull(matchPhase, "matchPhase");
        if (rank < 1) {
            throw new IllegalArgumentException("rank must be positive");
        }
        if (score < 0.0 || score > 1.0) {
            throw new IllegalArgumentException("score must be normalized");
        }
        matchedFields = List.copyOf(matchedFields == null ? List.of() : matchedFields);
        sourceLocation = sourceLocation == null ? "" : sourceLocation.trim();
        evidenceAvailable = evidenceAvailable && !sourceLocation.isBlank();
        explanation = explanation == null ? "" : explanation.trim();
        confidence = confidence == null ? Confidence.HEURISTIC : confidence;
        matchedTokens = List.copyOf(matchedTokens == null ? List.of() : matchedTokens);
        members = List.copyOf(members == null ? List.of() : members);
        if (omittedMemberCount < 0) {
            throw new IllegalArgumentException("omittedMemberCount must be non-negative");
        }
        // kind/module/moduleSource/location may be null for in-memory (non-Lucene) search paths
    }

    /**
     * Feature 127: copies ALL fields — including the new {@code kind}/{@code module}/
     * {@code moduleSource}/{@code location} — changing only {@code rank}. Use this at
     * re-rank copy sites to prevent silent field-drop bugs.
     */
    public RankedResult withRank(int newRank) {
        return new RankedResult(id, artifactId, name, qualifiedName, matchPhase, newRank, score,
                matchedFields, sourceLocation, evidenceAvailable, explanation, confidence, matchedTokens,
                kind, module, moduleSource, location, contentMatch, role, members, omittedMemberCount,
                seedSubjectId);
    }

    /**
     * Feature 296: copies ALL fields changing only {@code role}. Field-drop-safe (mirrors {@link #withRank}).
     */
    public RankedResult withRole(String newRole) {
        return new RankedResult(id, artifactId, name, qualifiedName, matchPhase, rank, score,
                matchedFields, sourceLocation, evidenceAvailable, explanation, confidence, matchedTokens,
                kind, module, moduleSource, location, contentMatch, newRole, members, omittedMemberCount,
                seedSubjectId);
    }

    /**
     * Feature 299: copies ALL fields changing only {@code seedSubjectId} (the subject-seed provenance).
     * Field-drop-safe (mirrors {@link #withRank}); used by RetrievalService to stamp the originating
     * subject id onto a subject-seed-injected row.
     */
    public RankedResult withSeedSubjectId(String newSeedSubjectId) {
        return new RankedResult(id, artifactId, name, qualifiedName, matchPhase, rank, score,
                matchedFields, sourceLocation, evidenceAvailable, explanation, confidence, matchedTokens,
                kind, module, moduleSource, location, contentMatch, role, members, omittedMemberCount,
                newSeedSubjectId);
    }

    /**
     * Feature 133: copies ALL fields — including the new {@code kind}/{@code module}/
     * {@code moduleSource}/{@code location} — changing only {@code confidence}. Used by the
     * negative-control suppression policy to cap a surviving BM25 row's reported confidence to an
     * honest band without disturbing rank/score/evidence. Field-drop-safe (mirrors {@link #withRank}).
     */
    public RankedResult withConfidence(Confidence newConfidence) {
        return new RankedResult(id, artifactId, name, qualifiedName, matchPhase, rank, score,
                matchedFields, sourceLocation, evidenceAvailable, explanation, newConfidence, matchedTokens,
                kind, module, moduleSource, location, contentMatch, role, members, omittedMemberCount,
                seedSubjectId);
    }

    /**
     * Feature 146: copies ALL fields changing only {@code contentMatch} (the CONTENT-match relationship
     * evidence). Field-drop-safe (mirrors {@link #withRank}); used by the index layer to attach the
     * defines/references label onto an otherwise-complete result.
     */
    public RankedResult withContentMatch(ContentMatchEvidence newContentMatch) {
        return new RankedResult(id, artifactId, name, qualifiedName, matchPhase, rank, score,
                matchedFields, sourceLocation, evidenceAvailable, explanation, confidence, matchedTokens,
                kind, module, moduleSource, location, newContentMatch, role, members, omittedMemberCount,
                seedSubjectId);
    }

    /**
     * Feature 297: copies ALL fields changing only {@code members} and {@code omittedMemberCount}.
     * Attached children always carry empty members (single-level nesting).
     */
    public RankedResult withMembers(List<RankedResult> newMembers, int newOmittedMemberCount) {
        List<RankedResult> stripped = (newMembers == null ? List.<RankedResult>of() : newMembers).stream()
                .map(child -> child.withMembers(List.of(), 0))
                .toList();
        return new RankedResult(id, artifactId, name, qualifiedName, matchPhase, rank, score,
                matchedFields, sourceLocation, evidenceAvailable, explanation, confidence, matchedTokens,
                kind, module, moduleSource, location, contentMatch, role, stripped, newOmittedMemberCount,
                seedSubjectId);
    }

    // ────────────────────────────────────────────────────────────────
    // Backward-defaulting convenience constructors
    // (all delegate to the full canonical constructor with null new fields / empty members)
    // ────────────────────────────────────────────────────────────────

    /**
     * Feature 299: 21-arg — the prior canonical form ending in {@code omittedMemberCount}; {@code
     * seedSubjectId} defaults to {@code null} so existing positional call sites compile and behave
     * unchanged (no subject-seed provenance ⇒ omit-when-null byte-identity).
     */
    public RankedResult(
            String id,
            String artifactId,
            String name,
            String qualifiedName,
            MatchPhase matchPhase,
            int rank,
            double score,
            List<String> matchedFields,
            String sourceLocation,
            boolean evidenceAvailable,
            String explanation,
            Confidence confidence,
            List<String> matchedTokens,
            String kind,
            String module,
            ModuleSource moduleSource,
            SourceLocation location,
            ContentMatchEvidence contentMatch,
            String role,
            List<RankedResult> members,
            int omittedMemberCount
    ) {
        this(id, artifactId, name, qualifiedName, matchPhase, rank, score, matchedFields, sourceLocation,
                evidenceAvailable, explanation, confidence, matchedTokens, kind, module, moduleSource,
                location, contentMatch, role, members, omittedMemberCount, null);
    }

    /** 19-arg — pre-297 full form that supplies role; members default empty / omittedMemberCount 0. */
    public RankedResult(
            String id,
            String artifactId,
            String name,
            String qualifiedName,
            MatchPhase matchPhase,
            int rank,
            double score,
            List<String> matchedFields,
            String sourceLocation,
            boolean evidenceAvailable,
            String explanation,
            Confidence confidence,
            List<String> matchedTokens,
            String kind,
            String module,
            ModuleSource moduleSource,
            SourceLocation location,
            ContentMatchEvidence contentMatch,
            String role
    ) {
        this(id, artifactId, name, qualifiedName, matchPhase, rank, score, matchedFields, sourceLocation,
                evidenceAvailable, explanation, confidence, matchedTokens, kind, module, moduleSource,
                location, contentMatch, role, List.of(), 0, null);
    }

    /** 17-arg — pre-146 full form (127 canonical) that supplies kind/module/moduleSource/location. */
    public RankedResult(
            String id,
            String artifactId,
            String name,
            String qualifiedName,
            MatchPhase matchPhase,
            int rank,
            double score,
            List<String> matchedFields,
            String sourceLocation,
            boolean evidenceAvailable,
            String explanation,
            Confidence confidence,
            List<String> matchedTokens,
            String kind,
            String module,
            ModuleSource moduleSource,
            SourceLocation location
    ) {
        this(id, artifactId, name, qualifiedName, matchPhase, rank, score, matchedFields, sourceLocation,
                evidenceAvailable, explanation, confidence, matchedTokens, kind, module, moduleSource,
                location, null, null, List.of(), 0, null);
    }

    /** 18-arg — pre-297 full form that supplies contentMatch; role defaults null. */
    public RankedResult(
            String id,
            String artifactId,
            String name,
            String qualifiedName,
            MatchPhase matchPhase,
            int rank,
            double score,
            List<String> matchedFields,
            String sourceLocation,
            boolean evidenceAvailable,
            String explanation,
            Confidence confidence,
            List<String> matchedTokens,
            String kind,
            String module,
            ModuleSource moduleSource,
            SourceLocation location,
            ContentMatchEvidence contentMatch
    ) {
        this(id, artifactId, name, qualifiedName, matchPhase, rank, score, matchedFields, sourceLocation,
                evidenceAvailable, explanation, confidence, matchedTokens, kind, module, moduleSource,
                location, contentMatch, null, List.of(), 0, null);
    }

    /** 13-arg — pre-127 sites that supply matchedTokens (the most common pre-127 form). */
    public RankedResult(
            String id,
            String artifactId,
            String name,
            String qualifiedName,
            MatchPhase matchPhase,
            int rank,
            double score,
            List<String> matchedFields,
            String sourceLocation,
            boolean evidenceAvailable,
            String explanation,
            Confidence confidence,
            List<String> matchedTokens
    ) {
        this(id, artifactId, name, qualifiedName, matchPhase, rank, score, matchedFields, sourceLocation,
                evidenceAvailable, explanation, confidence, matchedTokens, null, null, null, null, null, null,
                List.of(), 0);
    }

    /** 12-arg — pre-127 sites that don't supply matchedTokens. */
    public RankedResult(
            String id,
            String artifactId,
            String name,
            String qualifiedName,
            MatchPhase matchPhase,
            int rank,
            double score,
            List<String> matchedFields,
            String sourceLocation,
            boolean evidenceAvailable,
            String explanation,
            Confidence confidence
    ) {
        this(id, artifactId, name, qualifiedName, matchPhase, rank, score, matchedFields, sourceLocation,
                evidenceAvailable, explanation, confidence, List.of(), null, null, null, null, null, null,
                List.of(), 0);
    }

    /** 11-arg — pre-127 sites that don't supply confidence or matchedTokens. */
    public RankedResult(
            String id,
            String artifactId,
            String name,
            String qualifiedName,
            MatchPhase matchPhase,
            int rank,
            double score,
            List<String> matchedFields,
            String sourceLocation,
            boolean evidenceAvailable,
            String explanation
    ) {
        this(id, artifactId, name, qualifiedName, matchPhase, rank, score, matchedFields, sourceLocation,
                evidenceAvailable, explanation, Confidence.HEURISTIC, List.of(), null, null, null, null, null,
                null, List.of(), 0, null);
    }

    /** 7-arg compact form used by graph/flow construction sites. */
    public RankedResult(
            String id,
            String artifactId,
            MatchPhase matchPhase,
            int rank,
            double score,
            List<String> matchedFields,
            String explanation
    ) {
        this(id, artifactId, artifactId, "", matchPhase, rank, score, matchedFields, "", false, explanation,
                Confidence.HEURISTIC, List.of(), null, null, null, null, null, null, List.of(), 0, null);
    }

    public static RankedResult exact(String id, String artifactId, int rank) {
        return new RankedResult(id, artifactId, artifactId, "", MatchPhase.EXACT, rank, 1.0, List.of("id"), "",
                false, "Exact artifact ID match", Confidence.EXACT, List.of(), null, null, null, null, null, null,
                List.of(), 0);
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
