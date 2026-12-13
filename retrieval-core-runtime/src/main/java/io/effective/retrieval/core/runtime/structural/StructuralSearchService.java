package io.effective.retrieval.core.runtime.structural;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.SearchCursor;
import io.effective.retrieval.core.api.model.SearchCursorCodec;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.structural.KindGlobs;
import io.effective.retrieval.core.api.model.structural.MatchedAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate;
import io.effective.retrieval.core.api.model.structural.StructuralSearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.schema.StructuralAttributeRegistry;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.index.lucene.StructuralHit;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Feature 272 (D2, T035a/T037, US1) — the structural-search collaborator that keeps
 * {@code RetrievalService} thin: validate -> compile + execute (via {@link LuceneArtifactSearch}) ->
 * rank -> disclose ({@code matchedAttributes}) -> paginate. Confidence-honest, deterministic, bounded.
 *
 * <p>Ranking is the contractual {@code qualifiedName} -> {@code name} -> {@code id} total order
 * (FR-022). Confidence is the LOWEST band among a result's matched leaves (FR-023; uniformly
 * {@code EXACT} for the v1 parsed-declaration coverage). The advisory
 * {@code structural_search.leading_wildcard_scan} fires on a SUCCESSFUL execution when a branch is
 * leading-wildcard-only (FR-025a), WITHOUT changing the match set.
 */
public final class StructuralSearchService {

    /** Internal hard cap on the unranked hit set the index returns before service-side pagination. */
    private static final int MAX_HITS = 10_000;

    private final LuceneArtifactSearch artifactSearch;
    private final StructuralAttributeRegistry registry;
    private final Set<String> registeredKinds;
    private final StructuralQueryValidator validator;

    public StructuralSearchService(LuceneArtifactSearch artifactSearch, StructuralAttributeRegistry registry,
            Set<String> registeredKinds) {
        this.artifactSearch = artifactSearch;
        this.registry = registry;
        this.registeredKinds = registeredKinds == null ? Set.of() : Set.copyOf(registeredKinds);
        this.validator = new StructuralQueryValidator(registry, this.registeredKinds);
    }

    /**
     * Run the request against the given {@code generationId}/{@code freshness}. A validation failure
     * yields a rejection envelope (no rows, the stable diagnostic codes + refinement hints). A
     * not-indexed/stale generation reports the freshness state honestly on BOTH success and rejection.
     */
    public StructuralSearchOutcome search(StructuralSearchRequest request, String generationId,
            GenerationFreshnessState freshness) {
        String genId = generationId == null || generationId.isBlank() ? "not-indexed" : generationId;

        List<StructuralQueryValidator.Rejection> rejections = validator.validate(request.match());
        if (!rejections.isEmpty()) {
            return rejection(request, genId, freshness, rejections);
        }

        List<StructuralHit> hits = artifactSearch == null
                ? List.of()
                : artifactSearch.structuralSearch(request.match(), registeredKinds, MAX_HITS);

        // Build the disclosure + confidence per hit, then order deterministically.
        List<Row> rows = new ArrayList<>();
        for (StructuralHit hit : hits) {
            List<MatchedAttribute> matched = disclose(request.match(), hit);
            Confidence confidence = lowestBand(matched, request.match(), hit.kind());
            rows.add(new Row(hit, matched, confidence));
        }
        rows.sort(ROW_ORDER);

        return paginate(request, genId, freshness, rows);
    }

    // --- ordering ------------------------------------------------------------------------------

    private static final Comparator<Row> ROW_ORDER = Comparator
            .comparing((Row r) -> orderKey(r.hit().qualifiedName()))
            .thenComparing(r -> orderKey(r.hit().name()))
            .thenComparing(r -> orderKey(r.hit().id()));

    private static String orderKey(String value) {
        return value == null ? "" : value;
    }

    // --- pagination + envelope -----------------------------------------------------------------

    private StructuralSearchOutcome paginate(StructuralSearchRequest request, String genId,
            GenerationFreshnessState freshness, List<Row> rows) {
        String fingerprint = predicateFingerprint(request.match());
        int offset = decodeOffset(request.cursor(), genId, fingerprint, rows.size());
        int end = Math.min(rows.size(), offset + request.maxResults());
        List<Row> windowRows = new ArrayList<>(rows.subList(offset, end));

        // Build RankedResults for the window (rank assigned by order), then byte-trim by maxResponseSize.
        List<RankedResult> bounded = toRankedResults(windowRows, offset);
        int bytes = ResponseEstimator.searchBytes(bounded);
        boolean responseSizeTruncated = bytes > request.maxResponseSize();
        while (!bounded.isEmpty() && bytes > request.maxResponseSize()) {
            bounded.remove(bounded.size() - 1);
            windowRows.remove(windowRows.size() - 1);
            bytes = ResponseEstimator.searchBytes(bounded);
        }
        boolean skippedOversized = responseSizeTruncated && bounded.isEmpty() && offset < rows.size();
        int nextOffset = offset + bounded.size() + (skippedOversized ? 1 : 0);
        boolean hasMore = nextOffset < rows.size();

        ContinuationMetadata continuation = (hasMore || responseSizeTruncated)
                ? new ContinuationMetadata(
                SearchCursorCodec.encode(new SearchCursor(SearchCursor.CURRENT_VERSION, genId, fingerprint, nextOffset)),
                nextOffset,
                hasMore ? "structural-search --cursor <pageInfo.cursor>" : null,
                List.of("lower max_results", "narrow with a kind leaf", "add a literal-bearing leaf"), hasMore,
                responseSizeTruncated ? List.of("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY") : List.of())
                : null;

        List<String> diagnostics = new ArrayList<>();
        addFreshnessDiagnostic(diagnostics, freshness);
        // FR-025a advisory: a leading-wildcard-only branch (results unchanged).
        if (hasLeadingWildcardOnlyBranch(request.match())) {
            diagnostics.add(StructuralSearchDiagnosticCodes.LEADING_WILDCARD_SCAN);
        }

        int byteEstimate = request.detailLevel() != DetailLevel.FULL
                ? ResponseEstimator.conciseSearchBytes(bounded)
                : ResponseEstimator.searchBytes(bounded);
        PageInfo pageInfo = new PageInfo(rows.size(), bounded.size(), hasMore,
                rows.size() - nextOffset, continuation == null ? null : continuation.cursor(),
                byteEstimate, ResponseEstimator.tokens(byteEstimate));

        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>(genId, bounded,
                bounded.size() + " structural match(es)", bounded.stream().map(RankedResult::artifactId).toList(),
                responseSizeTruncated, ResponseEstimator.searchBytes(bounded), continuation, diagnostics,
                confidenceOf(bounded), List.of(), pageInfo);

        Map<String, List<MatchedAttribute>> sidecar = new LinkedHashMap<>();
        for (Row row : windowRows) {
            sidecar.put(row.hit().id(), row.matched());
        }
        return new StructuralSearchOutcome(response, sidecar);
    }

    private List<RankedResult> toRankedResults(List<Row> rows, int offset) {
        List<RankedResult> results = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            StructuralHit hit = row.hit();
            List<String> matchedFields = row.matched().stream().map(MatchedAttribute::key).toList();
            String sourceLocation = hit.sourceLocation() == null ? "" : hit.sourceLocation();
            results.add(new RankedResult(
                    hit.id(), hit.id(), hit.name(), hit.qualifiedName(), MatchPhase.EXACT,
                    offset + i + 1, 1.0, matchedFields, sourceLocation,
                    sourceLocation != null && !sourceLocation.isBlank(),
                    "Structural predicate match", row.confidence(), List.of(),
                    hit.kind(), null, null, hit.location(), null, roleFromHit(hit)));
        }
        return results;
    }

    private static ResponseConfidence confidenceOf(List<RankedResult> results) {
        if (results.isEmpty()) {
            return ResponseConfidence.neutral();
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        Confidence highest = null;
        Confidence lowest = null;
        for (RankedResult r : results) {
            Confidence c = r.confidence();
            counts.merge(c.name(), 1, Integer::sum);
            if (highest == null || c.ordinal() < highest.ordinal()) {
                highest = c;
            }
            if (lowest == null || c.ordinal() > lowest.ordinal()) {
                lowest = c;
            }
        }
        return new ResponseConfidence(highest, lowest, counts);
    }

    // --- matchedAttributes disclosure ----------------------------------------------------------

    private List<MatchedAttribute> disclose(StructuralPredicate predicate, StructuralHit hit) {
        // Collect every attribute leaf in the tree (kind leaves are not disclosed), then for each that
        // matched this hit's stored values, emit the concrete matched value(s) + any-match (MULTI) flag.
        Map<String, List<String>> leafGlobs = new LinkedHashMap<>();
        collectAttributeLeaves(predicate, leafGlobs);
        List<MatchedAttribute> disclosure = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : leafGlobs.entrySet()) {
            String attribute = entry.getKey();
            List<String> stored = hit.attrValues().getOrDefault(attribute, List.of());
            Set<String> matchedValues = new TreeSet<>();
            for (String glob : entry.getValue()) {
                for (String value : stored) {
                    if (globMatches(glob, value)) {
                        matchedValues.add(value);
                    }
                }
            }
            if (!matchedValues.isEmpty()) {
                boolean anyMatch = isMulti(attribute, hit.kind());
                disclosure.add(new MatchedAttribute(attribute, new ArrayList<>(matchedValues), anyMatch));
            }
        }
        return disclosure;
    }

    private static void collectAttributeLeaves(StructuralPredicate predicate, Map<String, List<String>> out) {
        switch (predicate) {
            case StructuralPredicate.And and -> and.clauses().forEach(c -> collectAttributeLeaves(c, out));
            case StructuralPredicate.Or or -> or.clauses().forEach(c -> collectAttributeLeaves(c, out));
            case StructuralPredicate.Leaf leaf -> {
                if (!"kind".equals(leaf.key())) {
                    out.computeIfAbsent(leaf.key(), unused -> new ArrayList<>()).add(leaf.glob());
                }
            }
        }
    }

    private boolean isMulti(String attribute, String kind) {
        if (registry == null || kind == null) {
            return false;
        }
        Optional<StructuralAttribute> declaration = registry.lookup(kind, attribute);
        return declaration.map(sa -> sa.cardinality()
                == io.effective.retrieval.core.api.model.structural.Cardinality.MULTI).orElse(false);
    }

    private Confidence lowestBand(List<MatchedAttribute> matched, StructuralPredicate predicate, String kind) {
        // Confidence = lowest band among matched leaves (FR-023). EXACT is the strongest band
        // (ordinal 0); "lowest band" = the WEAKEST provenance = the highest ordinal.
        Confidence lowest = Confidence.EXACT;
        for (MatchedAttribute attribute : matched) {
            Confidence band = bandFor(attribute.key(), kind);
            if (band.ordinal() > lowest.ordinal()) {
                lowest = band;
            }
        }
        return lowest;
    }

    private Confidence bandFor(String attribute, String kind) {
        if (registry != null && kind != null) {
            Optional<StructuralAttribute> declaration = registry.lookup(kind, attribute);
            if (declaration.isPresent()) {
                return declaration.get().confidence();
            }
        }
        return Confidence.EXACT;
    }

    // --- leading-wildcard advisory (FR-025a) ---------------------------------------------------

    private static boolean hasLeadingWildcardOnlyBranch(StructuralPredicate predicate) {
        // A branch is leading-wildcard-only when every literal-bearing constraint in it begins with a
        // wildcard AND there is no kind leaf to anchor it. Evaluated per OR-disjunct + the root branch.
        return branchIsLeadingWildcardOnly(predicate) || anyOrDisjunctLeadingWildcardOnly(predicate);
    }

    private static boolean anyOrDisjunctLeadingWildcardOnly(StructuralPredicate predicate) {
        return switch (predicate) {
            case StructuralPredicate.And and -> and.clauses().stream()
                    .anyMatch(StructuralSearchService::anyOrDisjunctLeadingWildcardOnly);
            case StructuralPredicate.Or or -> or.clauses().stream()
                    .anyMatch(d -> branchIsLeadingWildcardOnly(d) || anyOrDisjunctLeadingWildcardOnly(d));
            case StructuralPredicate.Leaf ignored -> false;
        };
    }

    private static boolean branchIsLeadingWildcardOnly(StructuralPredicate predicate) {
        List<StructuralPredicate.Leaf> leaves = new ArrayList<>();
        flattenConjunctiveLeaves(predicate, leaves);
        boolean hasKind = leaves.stream().anyMatch(l -> "kind".equals(l.key()));
        if (hasKind) {
            return false;
        }
        List<StructuralPredicate.Leaf> valued = leaves.stream()
                .filter(l -> !"kind".equals(l.key()))
                .filter(l -> KindGlobs.hasMetacharacter(l.glob()))
                .toList();
        if (valued.isEmpty()) {
            return false;
        }
        return valued.stream().allMatch(l -> !l.glob().isEmpty()
                && (l.glob().charAt(0) == '*' || l.glob().charAt(0) == '?'));
    }

    private static void flattenConjunctiveLeaves(StructuralPredicate predicate, List<StructuralPredicate.Leaf> out) {
        switch (predicate) {
            case StructuralPredicate.And and -> and.clauses().forEach(c -> flattenConjunctiveLeaves(c, out));
            case StructuralPredicate.Or ignored -> { /* OR introduces its own branches; not flattened here */ }
            case StructuralPredicate.Leaf leaf -> out.add(leaf);
        }
    }

    // --- rejection envelope --------------------------------------------------------------------

    private StructuralSearchOutcome rejection(StructuralSearchRequest request, String genId,
            GenerationFreshnessState freshness, List<StructuralQueryValidator.Rejection> rejections) {
        List<String> diagnostics = new ArrayList<>();
        for (StructuralQueryValidator.Rejection rejection : rejections) {
            diagnostics.add(rejection.code());
        }
        addFreshnessDiagnostic(diagnostics, freshness);

        List<RefinementHint> hints = new ArrayList<>();
        for (StructuralQueryValidator.Rejection rejection : rejections) {
            if (StructuralSearchDiagnosticCodes.UNKNOWN_ATTRIBUTE.equals(rejection.code())
                    && !rejection.suggestions().isEmpty()) {
                hints.add(new RefinementHint(SearchDiagnosticCodes.KIND_FILTER_SUGGESTED,
                        insertionOrdered("suggestedAttributes", rejection.suggestions(), "code", rejection.code()),
                        "Try a declared structural attribute: " + rejection.suggestions()));
            }
        }
        PageInfo pageInfo = new PageInfo(0, 0, false, 0, null, 0, 0);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>(genId, List.of(),
                "0 structural match(es) (rejected)", List.of(), false, 0, null, diagnostics,
                ResponseConfidence.neutral(), hints, pageInfo);
        return new StructuralSearchOutcome(response, Map.of());
    }

    private static void addFreshnessDiagnostic(List<String> diagnostics, GenerationFreshnessState freshness) {
        if (freshness == GenerationFreshnessState.NOT_INDEXED) {
            diagnostics.add("generation.not_indexed");
        } else if (freshness == GenerationFreshnessState.STALE) {
            diagnostics.add("graph.stale_generation");
        }
    }

    // --- cursor --------------------------------------------------------------------------------

    private static int decodeOffset(String cursor, String genId, String fingerprint, int total) {
        if (cursor == null || cursor.isBlank()) {
            return 0;
        }
        Optional<SearchCursor> decoded = SearchCursorCodec.decode(cursor);
        if (decoded.isEmpty()) {
            return 0;
        }
        SearchCursor sc = decoded.get();
        if (!genId.equals(sc.generationId()) || !fingerprint.equals(sc.parameterFingerprint())) {
            return 0;
        }
        return Math.min(Math.max(0, sc.offset()), total);
    }

    private static String predicateFingerprint(StructuralPredicate predicate) {
        String canonical = canonical(predicate);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private static String canonical(StructuralPredicate predicate) {
        return switch (predicate) {
            case StructuralPredicate.And and -> "AND(" + String.join(",",
                    and.clauses().stream().map(StructuralSearchService::canonical).toList()) + ")";
            case StructuralPredicate.Or or -> "OR(" + String.join(",",
                    or.clauses().stream().map(StructuralSearchService::canonical).toList()) + ")";
            case StructuralPredicate.Leaf leaf -> leaf.key() + "=" + leaf.glob();
        };
    }

    // --- glob matching (mirror of KindGlobs but over arbitrary stored values) ------------------

    private static boolean globMatches(String glob, String value) {
        return KindGlobs.matches(glob, value);
    }

    /** A scored hit + its disclosure + the merged confidence band. */
    private record Row(StructuralHit hit, List<MatchedAttribute> matched, Confidence confidence) {
    }

    private static String roleFromHit(StructuralHit hit) {
        List<String> roles = hit.attrValues().get("role");
        if (roles == null || roles.isEmpty()) {
            return null;
        }
        return roles.getFirst();
    }

    /** Feature 390: a two-key payload in INSERTION order — {@code Map.of} iterates in a per-JVM salted order. */
    private static java.util.Map<String, Object> insertionOrdered(String k1, Object v1, String k2, Object v2) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put(k1, v1);
        m.put(k2, v2);
        return m;
    }
}
