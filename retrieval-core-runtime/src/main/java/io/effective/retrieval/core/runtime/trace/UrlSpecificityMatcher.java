package io.effective.retrieval.core.runtime.trace;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Feature 169 (FR-003) — a pure, deterministic URL specificity matcher/ranker. It segments a query
 * URL and a candidate {@code urlPatterns} entry on {@code /}, aligns them segment-by-segment, decides
 * a match, and scores specificity: a literal segment is more specific than a {@code {var}}/path-var
 * segment, which is more specific than a {@code *} wildcard segment. {@code ${...}} property
 * placeholders are kept verbatim by the extractor and matched as LITERAL tokens (exact string
 * equality, never expanded). Trailing slashes are normalized on both sides before segmentation. A
 * pattern of unequal segment count matches only when a trailing {@code *} absorbs the remainder. No
 * I/O; no wall-clock dependence.
 */
public final class UrlSpecificityMatcher {

    private static final int WILDCARD_WEIGHT = 1000;

    /** A resolved candidate to rank: its id and the {@code urlPatterns} it declares. */
    public record Candidate(String candidateId, List<String> urlPatterns) {
        public Candidate {
            urlPatterns = List.copyOf(urlPatterns == null ? List.of() : urlPatterns);
        }
    }

    /** A candidate with its best (most specific) match, for ranked output. */
    public record RankedCandidate(String candidateId, TraceUrlMatch match) {
    }

    /** Match {@code query} against a single {@code pattern}; empty when there is no match. */
    public Optional<TraceUrlMatch> match(String query, String pattern) {
        List<String> q = segments(query);
        List<String> p = segments(pattern);
        boolean trailingWildcard = !p.isEmpty() && "*".equals(p.get(p.size() - 1));

        if (p.size() != q.size() && !trailingWildcard) {
            return Optional.empty();
        }
        if (trailingWildcard && q.size() < p.size() - 1) {
            // The wildcard absorbs zero-or-more trailing segments, but the fixed prefix must be present.
            return Optional.empty();
        }

        int literals = 0;
        int vars = 0;
        int wildcards = 0;
        int fixed = trailingWildcard ? p.size() - 1 : p.size();
        for (int i = 0; i < fixed; i++) {
            String patternSegment = p.get(i);
            String querySegment = q.get(i);
            if (isVariable(patternSegment)) {
                vars++;
            } else if (patternSegment.equals(querySegment)) {
                literals++;
            } else {
                return Optional.empty();
            }
        }
        if (trailingWildcard) {
            wildcards++;
        }
        int rank = wildcards * WILDCARD_WEIGHT + vars;
        String reason = literals + " literal segment(s), " + vars + " path-variable(s), "
                + wildcards + " wildcard(s)";
        return Optional.of(new TraceUrlMatch(pattern, rank, reason));
    }

    /** The most specific match among a candidate's patterns; empty when none match. */
    public Optional<TraceUrlMatch> bestMatch(String query, List<String> patterns) {
        TraceUrlMatch best = null;
        for (String pattern : patterns) {
            Optional<TraceUrlMatch> candidate = match(query, pattern);
            if (candidate.isEmpty()) {
                continue;
            }
            TraceUrlMatch value = candidate.get();
            if (best == null || value.specificityRank() < best.specificityRank()
                    || (value.specificityRank() == best.specificityRank()
                        && value.matchedPattern().compareTo(best.matchedPattern()) < 0)) {
                best = value;
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * Rank ALL matching candidates by {@code (specificityRank, candidateId)} (FR-003/SC-002): the
     * literal match ranks above the templated match; ties at equal specificity are tie-broken
     * deterministically by candidate id. Non-matching candidates are dropped (no fabricated match).
     */
    public List<RankedCandidate> rank(String query, List<Candidate> candidates) {
        List<RankedCandidate> ranked = new ArrayList<>();
        for (Candidate candidate : candidates) {
            bestMatch(query, candidate.urlPatterns())
                    .ifPresent(match -> ranked.add(new RankedCandidate(candidate.candidateId(), match)));
        }
        ranked.sort(Comparator.comparingInt((RankedCandidate r) -> r.match().specificityRank())
                .thenComparing(RankedCandidate::candidateId));
        return ranked;
    }

    private static boolean isVariable(String segment) {
        // A path-variable segment: {var} or :var. A ${...} property placeholder is NOT a variable —
        // it is a literal token kept verbatim by the extractor.
        if (segment.startsWith("${")) {
            return false;
        }
        return (segment.startsWith("{") && segment.endsWith("}")) || segment.startsWith(":");
    }

    private static List<String> segments(String url) {
        if (url == null) {
            return List.of();
        }
        String trimmed = url.trim();
        // Trailing-slash normalization (both query and pattern) before segmentation.
        while (trimmed.length() > 1 && trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.isEmpty()) {
            return List.of();
        }
        return List.of(trimmed.split("/", -1));
    }
}
