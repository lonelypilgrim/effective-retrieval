package io.effective.retrieval.core.runtime.service.resolve;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.structural.MatchedAttribute;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.index.lucene.NearMissCandidate;
import io.effective.retrieval.core.runtime.workflow.RecoveryHintBuilder;
import io.effective.retrieval.index.lucene.ResolveCandidate;
import io.effective.retrieval.index.lucene.ResolveSymbolCandidateHits;
import io.effective.retrieval.index.lucene.TokenNearMissCandidate;
import io.effective.retrieval.index.lucene.TokenNearMissHits;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 292 — shared resolution engine: classify → retrieve → per-branch post-filter → union →
 * order → limit/cap → envelope.
 */
public final class ResolveSymbolService {

    /**
     * Test-only post-order cap; production default is unbounded so only the user {@code limit} applies
     * at step 7.
     *
     * <p>Feature 357 (FR-003): PER-INSTANCE, not static. As a {@code static volatile} it was the
     * mechanism behind a reproduced cross-class failure — a test lowering it to 5 made
     * {@code ResolveScenarioContractTest.maxLimitFiftyAllowsLargerPage} see 5 candidates instead of 40,
     * because step 7 computes {@code Math.min(limit, cap)}. That victim never touches this seam and had
     * no reason to guard it, which is exactly why a cleanup-based fix cannot work.
     */
    private volatile int candidateScanCap = Integer.MAX_VALUE;

    /**
     * Feature 317 (FR-006, clarified 2026-08-09): at most five "did you mean" candidates. Enough to
     * cover a genuine ambiguity, small enough that a failure envelope stays trivial.
     */
    static final int NEAR_MISS_RETURN_CAP = 5;

    private final LuceneArtifactSearch artifactSearch;

    public ResolveSymbolService(LuceneArtifactSearch artifactSearch) {
        this.artifactSearch = artifactSearch;
    }

    /**
     * Test-only (feature 357: instance-scoped). Public only because the {@code with*} seam that reaches
     * it lives in the parent {@code service} package; nothing on the MCP or CLI path calls it.
     */
    public void setCandidateScanCapForTests(int cap) {
        candidateScanCap = cap;
    }

    public ResolveSymbolOutcome resolve(ResolveSymbolRequest request, String generationId,
            GenerationFreshnessState freshness) {
        return resolve(request, generationId, freshness, true);
    }

    /**
     * Feature 515 (FR-008): {@code tokenNearMisses=false} skips the token near-miss read. Search's name
     * arm and subject seeder read only the variant, the candidates and the diagnostics, and with no token
     * rows the no_match diagnostic is exactly the pre-515 one.
     */
    public ResolveSymbolOutcome resolve(ResolveSymbolRequest request, String generationId,
            GenerationFreshnessState freshness, boolean tokenNearMisses) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        String name = request == null || request.name() == null ? "" : request.name().trim();
        if (name.isEmpty()) {
            return rejectBlankName(generationId, freshness);
        }
        // Feature 319: the null arm is not defensive padding. `RetrievalService` constructs this
        // service with whatever `artifactSearch` it holds, and that field is null until a project is
        // bound — so an unbound project reached `hasIndex()` on null and threw. Nothing guarded it
        // because nothing routinely resolved before binding; feature 319's `subjectSeed` default-ON
        // put every search on this path and the blast-radius census surfaced the NPE immediately.
        // "No index object" and "an index object holding no index" are the same answer to a caller —
        // there is nothing to resolve against — so they share one code rather than teaching consumers
        // a distinction that changes nothing they can do next.
        if (artifactSearch == null || !artifactSearch.hasIndex()) {
            diagnostics.add(indexUnavailableDiagnostic(generationId));
            return ResolveSymbolOutcome.none(generationId, freshness, diagnostics);
        }
        int limit = clampLimit(request == null ? null : request.limit(), diagnostics, generationId);
        String kindHint = request == null ? null : request.kind();
        boolean kindRecognized = kindHint != null && !kindHint.isBlank() && artifactSearch.kindPresent(kindHint);
        if (kindHint != null && !kindHint.isBlank() && !kindRecognized) {
            diagnostics.add(invalidKindDiagnostic(kindHint, generationId));
        }

        List<SymbolNameForm.Interpretation> interpretations = SymbolNameForm.classify(name);
        boolean paging = request.callerPage() != null;
        if (paging && !CallerPages.accepts(request, generationId, freshness, kindRecognized, limit,
                interpretations.isEmpty())) {
            return CallerPages.reject(generationId, freshness, diagnostics);
        }
        if (interpretations.isEmpty()) {
            // No interpretation means no simple name to fuzzy-match against, so there is nothing
            // honest to suggest. Feature 317 leaves nearMisses empty here rather than guessing.
            diagnostics.add(noMatchDiagnostic(generationId));
            return ResolveSymbolOutcome.none(generationId, freshness, diagnostics);
        }

        List<ResolveCandidate> competing = new ArrayList<>();
        for (SymbolNameForm.Interpretation interp : interpretations) {
            String containingFqn = null;
            if (interp.formKind() == SymbolNameForm.FormKind.MEMBER && interp.typePart() != null
                    && !interp.typePart().isBlank()
                    && artifactSearch.ownerFqnPresent(interp.typePart())) {
                containingFqn = interp.typePart();
            }
            ResolveSymbolCandidateHits rawHits = artifactSearch.resolveSymbolCandidates(
                    interp.simpleName(),
                    interp.qualifiedName(),
                    kindRecognized ? kindHint : null,
                    containingFqn);
            if (rawHits.luceneCollectorTruncated()) {
                diagnostics.add(candidateScanTruncatedDiagnostic(generationId));
            }
            List<ResolveCandidate> raw = rawHits.candidates();
            List<ResolveCandidate> processed = switch (interp.formKind()) {
                case TYPE -> TypeBranch.apply(raw, kindHint, kindRecognized, interp.qualifiedName());
                case MEMBER -> MemberBranch.apply(raw, interp.typePart(), kindHint, kindRecognized,
                        interp.signature());
            };
            competing.addAll(processed);
        }

        List<ResolveCandidate> deduped = dedupeById(competing);
        deduped.sort(ResolveSymbolOrdering.CANDIDATE_ORDER);

        if (paging) {
            if (!diagnostics.isEmpty() || deduped.size() > candidateScanCap) {
                return CallerPages.reject(generationId, freshness, diagnostics);
            }
            if (deduped.size() > 1 || !"first".equals(request.callerPage())) {
                return CallerPages.window(deduped, request, generationId, freshness, limit);
            }
        }
        int cap = Math.min(limit, candidateScanCap);
        int total = deduped.size();
        List<ResolveCandidate> bounded = deduped.size() <= cap ? deduped : deduped.subList(0, cap);
        int omitted = Math.max(0, total - bounded.size());

        if (bounded.isEmpty()) {
            // Feature 317 (FR-006): the one path that carries "did you mean". Drawn from the same
            // simple-name field the exact resolve just failed against. Note the near-miss read does
            // NOT re-apply the type/member post-filters or the containingType narrowing, so for a
            // Type#member query a suggestion may belong to a different type — stated here because an
            // earlier comment overclaimed that a suggestion is always re-resolvable.
            // Feature 520 (FR-001): a dotted TYPE request orders its near-misses by qualified-name overlap and
            // collects every same-name artifact. Feature 521 (FR-001): a MEMBER request written with an owner does
            // the same against that owner. Every other request takes 317's read, unchanged.
            SymbolNameForm.Interpretation first = interpretations.getFirst();
            // Only a RECOGNIZED kind narrows. An unrecognized one already produced resolve.invalid_kind above;
            // narrowing by it as well would return an empty list that reads as "no near-misses exist" rather than
            // "your kind was wrong".
            String nearMissKind = kindRecognized ? kindHint : null;
            String dotted = dottedTypeName(first);
            String owner = dotted == null ? memberOwner(first) : null;
            List<NearMissCandidate> nearMisses = dotted != null
                    ? artifactSearch.resolveSymbolNearMisses(first.simpleName(), nearMissKind, NEAR_MISS_RETURN_CAP,
                            dotted)
                    : owner != null
                            ? artifactSearch.resolveSymbolMemberNearMisses(first.simpleName(), nearMissKind,
                                    NEAR_MISS_RETURN_CAP, owner)
                            : artifactSearch.resolveSymbolNearMisses(first.simpleName(), nearMissKind,
                                    NEAR_MISS_RETURN_CAP);
            // Feature 515: names built from the written name's pieces, read from the same simple name and
            // under the same kind rule. Its own bound, its own diagnostic (FR-005).
            List<TokenNearMissCandidate> tokenRows = List.of();
            if (tokenNearMisses) {
                TokenNearMissHits tokenHits = artifactSearch.resolveSymbolTokenNearMisses(
                        interpretations.getFirst().simpleName(), kindRecognized ? kindHint : null,
                        NEAR_MISS_RETURN_CAP);
                if (tokenHits.truncated()) {
                    diagnostics.add(tokenNearMissScanTruncatedDiagnostic(generationId));
                }
                tokenRows = tokenHits.rows();
            }
            // Built AFTER the lookups: the recommended action depends on whether anything was found.
            diagnostics.add(noMatchDiagnostic(generationId, nearMisses, tokenRows));
            return ResolveSymbolOutcome.none(generationId, freshness, diagnostics, nearMisses, tokenRows);
        }
        if (total == 1) {
            return ResolveSymbolOutcome.unique(toRef(bounded.get(0), 1), generationId, freshness, diagnostics);
        }
        List<ResolvedRef> rows = new ArrayList<>(bounded.size());
        for (int i = 0; i < bounded.size(); i++) {
            rows.add(toRef(bounded.get(i), i + 1));
        }
        return ResolveSymbolOutcome.candidates(rows, omitted, generationId, freshness, diagnostics);
    }

    private static List<ResolveCandidate> dedupeById(List<ResolveCandidate> candidates) {
        Set<String> seen = new LinkedHashSet<>();
        List<ResolveCandidate> out = new ArrayList<>();
        for (ResolveCandidate c : candidates) {
            if (seen.add(c.id())) {
                out.add(c);
            }
        }
        return out;
    }

    /** The stored coordinate when nothing was stored at all: present and honest (spec edge case). */
    private static final SourceLocation NO_COORDINATE =
            new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE);

    // Package-private for ResolveRefLocationTest (feature 505).
    static ResolvedRef toRef(ResolveCandidate candidate, int rank) {
        List<MatchedAttribute> matched = buildMatchedAttributes(candidate);
        return new ResolvedRef(
                candidate.id(),
                candidate.kind(),
                candidate.name(),
                blankToNull(candidate.qualifiedName()),
                candidate.confidence(),
                matched,
                candidate.sourceLocation() == null ? "" : candidate.sourceLocation(),
                // Feature 505 (plan gate r1): a candidate without a location would otherwise drop the
                // row's key silently. The Lucene read never passes null; a hand-built candidate may.
                java.util.Objects.requireNonNullElse(candidate.location(), NO_COORDINATE),
                rank);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    static List<MatchedAttribute> buildMatchedAttributes(ResolveCandidate candidate) {
        List<MatchedAttribute> out = new ArrayList<>();
        out.add(new MatchedAttribute("name", List.of(candidate.name()), false));
        String qn = candidate.qualifiedName();
        if (qn != null && !qn.isBlank()) {
            out.add(new MatchedAttribute("qualifiedName", List.of(qn), false));
        }
        String containing = TypeBranch.firstContainingType(candidate);
        if (containing != null && !containing.isBlank()) {
            out.add(new MatchedAttribute("containingType", List.of(containing), false));
        }
        return List.copyOf(out);
    }

    private static int clampLimit(Integer raw, List<Diagnostic> diagnostics, String generationId) {
        if (raw == null) {
            return ResolveSymbolRequest.DEFAULT_LIMIT;
        }
        int value = raw;
        if (value <= 0) {
            diagnostics.add(limitClampedDiagnostic(value, ResolveSymbolRequest.DEFAULT_LIMIT, generationId));
            return ResolveSymbolRequest.DEFAULT_LIMIT;
        }
        if (value > ResolveSymbolRequest.MAX_LIMIT) {
            diagnostics.add(limitClampedDiagnostic(value, ResolveSymbolRequest.MAX_LIMIT, generationId));
            return ResolveSymbolRequest.MAX_LIMIT;
        }
        return value;
    }

    private static ResolveSymbolOutcome rejectBlankName(String generationId, GenerationFreshnessState freshness) {
        String gen = safeGeneration(generationId);
        Diagnostic diagnostic = new Diagnostic(
                ResolveDiagnosticCodes.BLANK_NAME,
                DiagnosticSeverity.ERROR,
                "name is required and must be non-blank after trim.",
                List.of(),
                null,
                List.of(),
                "Supply a non-blank symbol name.",
                gen,
                "core-runtime",
                Map.of());
        return new ResolveSymbolOutcome(
                ResolveSymbolOutcome.Variant.NONE,
                null,
                List.of(),
                0,
                false,
                generationId,
                freshness,
                List.of(diagnostic));
    }

    private static Diagnostic noMatchDiagnostic(String generationId) {
        return noMatchDiagnostic(generationId, List.of(), List.of());
    }

    /**
     * Feature 520 (FR-001): the written dotted name when the first interpretation is a dotted TYPE (514's
     * "dotted TYPE interpretation"), else null. Undotted names, MEMBER forms, {@code Type#member} and a
     * lowercase-tail dotted name all return null; a MEMBER form with an owner then takes 521's read
     * ({@link #memberOwner}), and the rest keep 317's.
     */
    static String dottedTypeName(SymbolNameForm.Interpretation first) {
        if (first.formKind() != SymbolNameForm.FormKind.TYPE) {
            return null;
        }
        String qualifiedName = first.qualifiedName();
        return qualifiedName == null || qualifiedName.isBlank() ? null : qualifiedName;
    }

    /**
     * Feature 521 (FR-001): the owner a member name was written under ({@code Outer} in {@code Outer#build},
     * {@code com.acme.Outer} in {@code com.acme.Outer.total}) when the first interpretation is a MEMBER with a
     * non-blank type part, else null. An owner-less {@code #member} and every TYPE-first form return null.
     */
    static String memberOwner(SymbolNameForm.Interpretation first) {
        if (first.formKind() != SymbolNameForm.FormKind.MEMBER) {
            return null;
        }
        String typePart = first.typePart();
        return typePart == null || typePart.isBlank() ? null : typePart;
    }

    /**
     * Feature 317 (FR-007): the recommended action branches on whether "did you mean" found
     * anything.
     *
     * <p>With candidates, the agent should re-resolve using one of them. With none, suggesting
     * another resolve would be a loop — there is nothing to resolve to — so the recovery points at
     * {@code search_artifacts} instead. The two sub-cases are the reason a single string would be
     * insufficient here.
     */
    private static Diagnostic noMatchDiagnostic(String generationId, List<NearMissCandidate> nearMisses,
            List<TokenNearMissCandidate> tokenNearMisses) {
        RecoveryHintBuilder hints = new RecoveryHintBuilder();
        // Feature 515 (FR-006): token rows name the lists present; without them, exactly the 317 branch.
        String action = !tokenNearMisses.isEmpty()
                ? hints.retryWithTokenNearMiss(!nearMisses.isEmpty()).reason()
                : nearMisses.isEmpty()
                        ? hints.searchInsteadOfResolving().reason()
                        : hints.retryWithNearMiss().reason();
        return new Diagnostic(
                ResolveDiagnosticCodes.NO_MATCH,
                DiagnosticSeverity.INFO,
                "No competing candidates matched the symbol name.",
                List.of(),
                null,
                List.of(),
                action,
                safeGeneration(generationId),
                "core-runtime",
                Map.of());
    }

    private static Diagnostic indexUnavailableDiagnostic(String generationId) {
        return new Diagnostic(
                ResolveDiagnosticCodes.INDEX_UNAVAILABLE,
                DiagnosticSeverity.WARN,
                "The artifact index is not bound or has no generation.",
                List.of(),
                null,
                List.of(),
                // Feature 317 (FR-007): the SHARED remediation, rendered through the same builder
                // search_artifacts uses for retrieval.not_indexed. Both surfaces describe the same
                // condition, so an operator must not be handed two wordings for one problem.
                new RecoveryHintBuilder().indexProject().reason(),
                safeGeneration(generationId),
                "core-runtime",
                Map.of());
    }

    private static Diagnostic invalidKindDiagnostic(String kind, String generationId) {
        return new Diagnostic(
                ResolveDiagnosticCodes.INVALID_KIND,
                DiagnosticSeverity.WARN,
                "kind hint '" + kind + "' is not present in the served index; hint ignored.",
                List.of(),
                null,
                List.of(),
                "Omit kind or use a kind value present in the index.",
                safeGeneration(generationId),
                "core-runtime",
                Map.of("kind", kind));
    }

    private static Diagnostic limitClampedDiagnostic(int requested, int applied, String generationId) {
        return new Diagnostic(
                ResolveDiagnosticCodes.LIMIT_CLAMPED,
                DiagnosticSeverity.WARN,
                "limit " + requested + " clamped to " + applied + ".",
                List.of(),
                null,
                List.of(),
                "Use a limit between 1 and " + ResolveSymbolRequest.MAX_LIMIT + ".",
                safeGeneration(generationId),
                "core-runtime",
                Map.of("requested", String.valueOf(requested), "applied", String.valueOf(applied)));
    }

    private static Diagnostic candidateScanTruncatedDiagnostic(String generationId) {
        return new Diagnostic(
                ResolveDiagnosticCodes.CANDIDATE_SCAN_TRUNCATED,
                DiagnosticSeverity.WARN,
                "Lucene collector cap reached before all name matches were materialized; recall may be degraded.",
                List.of(),
                null,
                List.of(),
                "Narrow the symbol name or add a kind or owner hint.",
                safeGeneration(generationId),
                "core-runtime",
                Map.of());
    }

    private static Diagnostic tokenNearMissScanTruncatedDiagnostic(String generationId) {
        return new Diagnostic(
                ResolveDiagnosticCodes.TOKEN_NEAR_MISS_SCAN_TRUNCATED,
                DiagnosticSeverity.INFO,
                "The token near-miss read reached its bound; the rows are the best among those read.",
                List.of(),
                null,
                List.of(),
                "Re-issue resolve_symbol with a kind hint to narrow the token near-miss read.",
                safeGeneration(generationId),
                "core-runtime",
                Map.of());
    }

    private static String safeGeneration(String generationId) {
        return generationId == null || generationId.isBlank() ? "not-indexed" : generationId;
    }
}
