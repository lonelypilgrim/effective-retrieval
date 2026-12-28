package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * Feature 169 (Capability 1) — composes the {@code trace_from_entrypoint} read-model: enumerate
 * candidates → rank by URL specificity → resolve handler links → bounded forward {@code calls}* walk
 * (allowedLinkTypes = {calls} only) → HONEST-EMPTY tables (rare direct method→table edge harvested if
 * present) → method-level covering tests. Honest emptiness with a stable-coded diagnostic on every
 * unhappy path; never fabricated; every hop evidence-labelled with the producing band verbatim.
 */
public final class EntrypointTraceReadModel {

    static final Set<String> HTTP_VERBS = Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS");

    private final io.effective.retrieval.core.api.model.GraphSnapshot snapshot;
    private final Function<String, Optional<Artifact>> lookup;
    private final FlowRunner flowRunner;
    private final Function<String, TestCoverageView> testCoverage;
    private final TraceHopFactory hops;
    private final UrlSpecificityMatcher matcher;
    private final String generationId;
    private final GenerationFreshnessState freshnessState;
    // Feature 249 (FR-004, D2/D5): the plugin-contributed entrypoint-kind recognition + handler-chain
    // resolution, replacing the removed hardcoded ENTRYPOINT_KINDS set + resolveHandler switch.
    private final EntrypointKindRegistry registry;

    public EntrypointTraceReadModel(io.effective.retrieval.core.api.model.GraphSnapshot snapshot,
                                    Function<String, Optional<Artifact>> lookup,
                                    FlowRunner flowRunner,
                                    Function<String, TestCoverageView> testCoverage,
                                    String generationId,
                                    GenerationFreshnessState freshnessState,
                                    EntrypointKindRegistry registry) {
        this.snapshot = snapshot;
        this.lookup = lookup;
        this.flowRunner = flowRunner;
        this.testCoverage = testCoverage;
        // Feature 525 (FR-007): a downstream row reads its reached artifact snapshot-first (O(1)); the index is read
        // only on a snapshot miss. Handler hops keep the index lookup (fromLink).
        this.hops = new TraceHopFactory(lookup, id -> snapshot.artifact(id).or(() -> lookup.apply(id)));
        this.matcher = new UrlSpecificityMatcher();
        this.generationId = generationId;
        this.freshnessState = freshnessState;
        this.registry = registry == null ? EntrypointKindRegistry.empty() : registry;
    }

    public EntrypointTraceResult compose(String entrypoint, String method, int maxDepth, int maxResults,
                                         String cursor) {
        return compose(entrypoint, method, maxDepth, maxResults, cursor, null, Integer.MAX_VALUE);
    }

    /**
     * Feature 524 (FR-004; plan D2): as {@link #compose(String, String, int, int, String)}, with each page's row count
     * chosen so that {@code servedBytes} of the page fits {@code budget} ({@link TracePageFit}). A {@code null}
     * {@code servedBytes} pages by row count alone.
     */
    public EntrypointTraceResult compose(String entrypoint, String method, int maxDepth, int maxResults,
                                         String cursor, ToIntFunction<? super EntrypointTraceResult> servedBytes,
                                         int budget) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        TraceSegmentCursorCodec.DecodeResult decoded =
                TracePager.decode(cursor, generationId, "entrypoint", diagnostics);

        List<EntrypointCandidate> candidates = resolveCandidates(entrypoint, method, diagnostics);

        // The downstream/tables/tests sections trace from the FIRST resolved+handled candidate (the most
        // specific). Other candidates remain listed (no silent collapse) but only the primary is expanded.
        EntrypointCandidate primary = candidates.stream()
                .filter(c -> c.handler() != null)
                .findFirst().orElse(null);

        List<TraceHop> downstream = new ArrayList<>();
        List<TraceHop> tables = new ArrayList<>();
        List<TraceHop> tests = new ArrayList<>();

        if (primary != null) {
            String handlerId = primary.handler().artifactId();
            FlowExplanationResult flow = flowRunner.run(handlerId, maxDepth);
            // Downstream calls ordered by (hopDistance, artifactId), de-duplicated.
            downstream = orderByDistanceThenId(flow.steps());

            tables.addAll(harvestDirectTables(handlerId, flow.steps()));
            tests.addAll(coveringTests(handlerId));
        }

        if (primary == null && !candidates.isEmpty() && candidates.stream().allMatch(c -> c.handler() == null)) {
            // Feature 262 (FR-006, RC-001): the ADDITIVE typed terminal. When an unresolved candidate's
            // artifact carries the generic `engine`/`declaredTarget` fields (a non-java service entrypoint),
            // surface them on the diagnostic payload so the dead-end is typed + informative (engine + target),
            // not flat. Guarded on presence → existing kinds (no such fields) carry NEITHER key, so their
            // diagnostic payload is BYTE-IDENTICAL.
            Map<String, Object> details = typedTerminalDetails(candidates);
            diagnostics.add(TraceDiagnostics.of("entrypoint.unresolved_handler", DiagnosticSeverity.WARN,
                    "No resolved entrypoint candidate has a handler.", generationId,
                    candidates.stream().map(EntrypointCandidate::artifactId).toList(), details));
            // Feature 263 (FR-004): ADDITIVE tables-off-entrypoint harvest. For a non-Java terminal (no
            // `java.method` handler), harvest `writes`→`db.table` links off the DEEPEST REACHED artifact (the
            // service entrypoint, reusing 262's deepest-reached attribution) into the `tables` segment. The
            // handler chain + walk are untouched; the typed terminal above is retained. Presence-guarded: the
            // harvest fires only when such a link exists off the terminal (only the opt-in entity-auto path
            // produces one), so existing kinds (no such links) carry an EMPTY result → byte-identical 262.
            tables.addAll(harvestEntrypointTerminalTables(candidates));
        }
        if (primary != null && tables.isEmpty()) {
            diagnostics.add(TraceDiagnostics.info("entrypoint.no_persistence_hop",
                    "No persistence hop reached from the entrypoint; use trace_from_table for the table "
                            + "direction.", generationId));
        }
        if (primary != null && tests.isEmpty()) {
            diagnostics.add(TraceDiagnostics.info("entrypoint.no_covering_tests",
                    "No covering tests found for the handler method.", generationId));
        }

        // Paging across the four ordered segments; feature 524 picks the row count per page (TracePageFit).
        List<EntrypointCandidate> allCandidates = candidates;
        List<TraceHop> allDownstream = downstream;
        List<Integer> sizes = List.of(candidates.size(), downstream.size(), tables.size(), tests.size());
        int byteEstimate = TraceByteEstimator.entrypointBytes(candidates, downstream, tables, tests);
        BiFunction<Integer, List<Diagnostic>, EntrypointTraceResult> pageOfSize = (rows, extra) -> {
            TraceSegmentPager.Page page = TracePager.page(sizes, byteEstimate, decoded, rows, generationId);
            List<EntrypointCandidate> pagedCandidates =
                    TracePager.pick(allCandidates, page.includedIndexesPerSegment().get(0));
            List<TraceHop> pagedDownstream = TracePager.pick(allDownstream, page.includedIndexesPerSegment().get(1));
            List<TraceHop> pagedTables = TracePager.pick(tables, page.includedIndexesPerSegment().get(2));
            List<TraceHop> pagedTests = TracePager.pick(tests, page.includedIndexesPerSegment().get(3));

            List<TraceHop> allHops = new ArrayList<>();
            pagedCandidates.stream().map(EntrypointCandidate::handler).filter(java.util.Objects::nonNull)
                    .forEach(allHops::add);
            allHops.addAll(pagedDownstream);
            allHops.addAll(pagedTables);
            allHops.addAll(pagedTests);

            List<Diagnostic> pageDiagnostics = new ArrayList<>(diagnostics);
            pageDiagnostics.addAll(extra);
            TraceResponseEnvelope envelope = TracePager.envelope(entrypoint, maxDepth, maxResults, page,
                    allHops, freshnessState, pageDiagnostics);
            return new EntrypointTraceResult(envelope, pagedCandidates, pagedDownstream, pagedTables, pagedTests);
        };
        int before = TracePager.rowsBefore(sizes, decoded);
        int total = sizes.stream().mapToInt(Integer::intValue).sum();
        return TracePageFit.fit(pageOfSize, servedBytes, budget, maxResults, total - before, before, "entrypoint",
                generationId);
    }

    // ----------------------------------------------------------------- candidate resolution

    private List<EntrypointCandidate> resolveCandidates(String entrypoint, String method,
                                                        List<Diagnostic> diagnostics) {
        List<Artifact> all = enumerateByKind();
        java.util.Map<String, Artifact> byId = new java.util.LinkedHashMap<>();
        for (Artifact artifact : all) {
            byId.put(artifact.id(), artifact);
        }
        List<RankedRaw> ranked = new ArrayList<>();

        // URL-pattern candidates (spring.endpoint, web.mapping) via the specificity matcher.
        List<UrlSpecificityMatcher.Candidate> urlCandidates = new ArrayList<>();
        for (Artifact artifact : all) {
            List<String> patterns = stringList(storedPatterns(artifact));
            if (!patterns.isEmpty()) {
                urlCandidates.add(new UrlSpecificityMatcher.Candidate(artifact.id(), patterns));
            }
        }
        for (UrlSpecificityMatcher.RankedCandidate rc : matcher.rank(entrypoint, urlCandidates)) {
            // Use the SNAPSHOT artifact (preserves list-typed fields like httpMethods), not the Lucene view.
            Artifact artifact = byId.get(rc.candidateId());
            ranked.add(new RankedRaw(artifact, rc.match().specificityRank(), rc.match().specificityReason()));
        }

        // Job/name candidates (scheduling.*) via plain name/id match — no URL patterns.
        for (Artifact artifact : all) {
            if (!stringList(artifact.fields().get("urlPatterns")).isEmpty()) {
                continue;
            }
            if (nameMatches(artifact, entrypoint)) {
                ranked.add(new RankedRaw(artifact, 0, "name match"));
            }
        }

        ranked.sort(Comparator.comparingInt((RankedRaw r) -> r.rank).thenComparing(r -> r.artifact.id()));

        if (ranked.isEmpty()) {
            diagnostics.add(TraceDiagnostics.warn("entrypoint.no_match",
                    "No entrypoint artifact matched: " + entrypoint, generationId));
            return List.of();
        }

        // Apply the optional method? filter (FR-009/Q3).
        MethodFilter filter = MethodFilter.parse(method);
        if (filter != null) {
            diagnostics.add(TraceDiagnostics.info("entrypoint.method_filter_interpretation",
                    filter.verb()
                            ? "method '" + filter.value() + "' interpreted as an HTTP verb filter."
                            : "method '" + filter.value() + "' interpreted as a handler-method-name filter.",
                    generationId));
        }

        List<EntrypointCandidate> result = new ArrayList<>();
        boolean allVerbsMatched = false;
        for (RankedRaw raw : ranked) {
            // Feature 261 (D-1a-i): the kind-dispatched terminal resolver returns a LIST of terminal hops.
            // A single-hop (terminalFanOut=false) kind returns a singleton via the byte-identical
            // firstLink MIN(targetId) walk; a fan-out kind returns ALL matched terminals ordered by target
            // id ascending (the lowest-id primary is therefore first → it is the candidate compose expands).
            List<TraceHop> handlerHops = resolveHandlerHops(raw.artifact);
            List<String> httpMethods = stringList(storedMethods(raw.artifact));
            if (handlerHops.size() > 1) {
                diagnostics.add(ambiguousHandlerDiagnostic(raw.artifact.id(), handlerHops));
            }
            if (handlerHops.isEmpty()) {
                // 0 terminals → one unresolved candidate (unchanged unresolved_handler path).
                if (filter != null) {
                    MatchVerdict verdict = filter.matches(raw.artifact, httpMethods, null);
                    if (!verdict.matched()) {
                        continue;
                    }
                    if (verdict.allVerbs()) {
                        allVerbsMatched = true;
                    }
                }
                result.add(new EntrypointCandidate(raw.artifact.id(), raw.artifact.kind(), entrypoint,
                        raw.rank, raw.reason, httpMethods, null,
                        "Entrypoint resolved but no handler link found."));
                continue;
            }
            // 1 or N terminals → one candidate row per terminal hop (no silent collapse for fan-out kinds).
            for (TraceHop handler : handlerHops) {
                if (filter != null) {
                    MatchVerdict verdict = filter.matches(raw.artifact, httpMethods, handler);
                    if (!verdict.matched()) {
                        continue;
                    }
                    if (verdict.allVerbs()) {
                        allVerbsMatched = true;
                    }
                }
                result.add(new EntrypointCandidate(raw.artifact.id(), raw.artifact.kind(), entrypoint,
                        raw.rank, raw.reason, httpMethods, handler, null));
            }
        }

        if (filter != null && result.isEmpty()) {
            diagnostics.add(TraceDiagnostics.warn("entrypoint.method_filter_removed_all",
                    "The method filter '" + method + "' removed all candidates.", generationId));
        }
        if (allVerbsMatched) {
            diagnostics.add(TraceDiagnostics.info("entrypoint.all_verbs_match",
                    "An all-verbs endpoint (empty httpMethods) matched the verb filter.", generationId));
        }
        return result;
    }

    private List<Artifact> enumerateByKind() {
        List<Artifact> result = new ArrayList<>();
        for (Artifact artifact : snapshot.artifacts()) {
            if (registry.isEntrypointKind(artifact.kind())) {
                result.add(artifact);
            }
        }
        result.sort(Comparator.comparing(Artifact::id));
        return result;
    }

    private static boolean nameMatches(Artifact artifact, String query) {
        if (query == null || query.isBlank()) {
            return false;
        }
        return artifact.name().contains(query) || artifact.id().contains(query)
                || (artifact.qualifiedName() != null && artifact.qualifiedName().contains(query));
    }

    /**
     * Feature 249 (D2/D5) + Feature 261 (D-1a-i): the kind-dispatched terminal resolver. An EMPTY chain
     * (SELF) resolves to a singleton self-hop. A non-empty chain is walked hop-by-hop from the entrypoint
     * taking the deterministic per-hop {@code firstLink} (MIN(targetId) tie-break) up to the LAST
     * (terminal) link; the terminal hop fans out only when the kind declared {@code terminalFanOut=true}:
     * then ALL matching terminal links are returned ordered by target id ascending (lowest first = the
     * primary). For every pre-261 kind ({@code terminalFanOut=false}) the terminal is a singleton via the
     * same MIN(targetId) walk — BYTE-IDENTICAL even when the snapshot carries &gt;1 terminal link (the flag,
     * not the link cardinality, pins it). A missing non-terminal hop link → empty list (null handler).
     */
    private List<TraceHop> resolveHandlerHops(Artifact entrypoint) {
        List<String> chain = registry.handlerChain(entrypoint.kind());
        if (chain.isEmpty()) {
            return List.of(hops.fromArtifact(entrypoint));
        }
        String currentId = entrypoint.id();
        // Walk every hop EXCEPT the last with the singleton MIN(targetId) tie-break.
        for (int i = 0; i < chain.size() - 1; i++) {
            Link link = firstLink(currentId, chain.get(i));
            if (link == null) {
                return List.of();
            }
            currentId = link.targetId();
        }
        String terminalType = chain.get(chain.size() - 1);
        if (registry.fansOut(entrypoint.kind())) {
            List<TraceHop> fanned = new ArrayList<>();
            for (Link link : terminalLinksSortedByTargetId(currentId, terminalType)) {
                fanned.add(hops.fromLink(link.targetId(), link));
            }
            return fanned;
        }
        Link terminal = firstLink(currentId, terminalType);
        if (terminal == null) {
            return List.of();
        }
        return List.of(hops.fromLink(terminal.targetId(), terminal));
    }

    private Link firstLink(String sourceId, String linkType) {
        Link best = null;
        for (Link link : snapshot.linksFrom(sourceId)) {
            if (linkType.equals(link.type())
                    && (best == null || link.targetId().compareTo(best.targetId()) < 0)) {
                best = link;
            }
        }
        return best;
    }

    /** Feature 261: ALL links of {@code linkType} from {@code sourceId}, ordered by target id ascending. */
    private List<Link> terminalLinksSortedByTargetId(String sourceId, String linkType) {
        List<Link> matched = new ArrayList<>();
        for (Link link : snapshot.linksFrom(sourceId)) {
            if (linkType.equals(link.type())) {
                matched.add(link);
            }
        }
        matched.sort(Comparator.comparing(Link::targetId));
        return matched;
    }

    /**
     * Feature 261 (FR-007/FR-008): the new trace-time WARN naming the entrypoint + EVERY matched handler id
     * and stating that the expanded primary (lowest target id) is an arbitrary pick. The non-primary
     * terminals still surface as listed candidate rows (no silent collapse).
     */
    private Diagnostic ambiguousHandlerDiagnostic(String entrypointId, List<TraceHop> handlerHops) {
        List<String> candidateIds = handlerHops.stream().map(TraceHop::artifactId).toList();
        String primaryId = candidateIds.get(0);
        String message = "Entrypoint '" + entrypointId + "' resolves to " + candidateIds.size()
                + " ambiguous handlers: " + String.join(", ", candidateIds)
                + ". The expanded primary '" + primaryId
                + "' (lowest target id) is an arbitrary pick; all candidates are listed.";
        return TraceDiagnostics.of("entrypoint.ambiguous_handler", DiagnosticSeverity.WARN, message,
                generationId, candidateIds, Map.of("entrypoint", entrypointId, "primary", primaryId,
                        "candidates", candidateIds));
    }

    // ----------------------------------------------------------------- downstream / tables / tests

    private List<TraceHop> orderByDistanceThenId(List<FlowStep> steps) {
        List<FlowStep> ordered = new ArrayList<>(steps);
        ordered.sort(Comparator.comparingInt(FlowStep::distance).thenComparing(FlowStep::artifactId));
        List<TraceHop> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (FlowStep step : ordered) {
            if (seen.add(step.artifactId())) {
                result.add(hops.fromFlowStep(step));
            }
        }
        return result;
    }

    private List<TraceHop> harvestDirectTables(String handlerId, List<FlowStep> steps) {
        // v1: only a DIRECT java.method -> db.table reads/writes edge is harvested (rare). The MyBatis
        // mapper TYPE is unreachable from a reached method, so no mapper table appears here (C-1).
        Set<String> methodIds = new LinkedHashSet<>();
        methodIds.add(handlerId);
        for (FlowStep step : steps) {
            methodIds.add(step.artifactId());
        }
        List<TraceHop> tables = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String methodId : methodIds) {
            Artifact src = lookup.apply(methodId).orElse(null);
            if (src == null || !"java.method".equals(src.kind())) {
                continue;
            }
            List<Link> links = new ArrayList<>();
            for (Link link : snapshot.linksFrom(methodId)) {
                if (("reads".equals(link.type()) || "writes".equals(link.type()))
                        && targetKind(link.targetId()).equals("db.table")) {
                    links.add(link);
                }
            }
            links.sort(Comparator.comparing(Link::targetId));
            for (Link link : links) {
                if (seen.add(link.targetId())) {
                    tables.add(hops.fromLink(link.targetId(), link));
                }
            }
        }
        return tables;
    }

    /**
     * Feature 263 (FR-004) — harvest {@code writes}→{@code db.table} links off the deepest reached
     * service-entrypoint terminal into the {@code tables} segment, for the non-Java terminal case (the
     * {@code primary == null} typed-terminal branch). Reuses 262's {@link #deepestReachedArtifact} so a route
     * reached via the join attributes the harvest to the SERVICE entrypoint (not the route). Only DB-table
     * targets that are actually INDEXED are surfaced (the same non-dangling discipline the minting extractor
     * applies). The result is EMPTY for every kind that carries no such link off its terminal, so the existing
     * kinds + 261/262 traces are byte-identical. The {@code writes} v1 scope matches FR-004 (entity-auto is
     * 100% mutations).
     */
    private List<TraceHop> harvestEntrypointTerminalTables(List<EntrypointCandidate> candidates) {
        List<TraceHop> tables = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        // Mirror typedTerminalDetails' candidate iteration: the FIRST candidate whose deepest-reached terminal
        // carries a writes→db.table link wins (candidates are sorted by id → deterministic).
        for (EntrypointCandidate candidate : candidates) {
            Artifact entrypoint = snapshot.artifact(candidate.artifactId()).orElse(null);
            if (entrypoint == null) {
                continue;
            }
            Artifact terminalArtifact = deepestReachedArtifact(entrypoint);
            List<Link> links = new ArrayList<>();
            for (Link link : snapshot.linksFrom(terminalArtifact.id())) {
                // Non-dangling guard read off the SNAPSHOT (the materialized graph), consistent with the rest
                // of this read model — the db.table node must be present in the snapshot to be harvested.
                if ("writes".equals(link.type())
                        && snapshot.artifact(link.targetId()).map(Artifact::kind)
                                .filter("db.table"::equals).isPresent()) {
                    links.add(link);
                }
            }
            if (links.isEmpty()) {
                continue;
            }
            links.sort(Comparator.comparing(Link::targetId));
            for (Link link : links) {
                if (seen.add(link.targetId())) {
                    tables.add(hops.fromLink(link.targetId(), link));
                }
            }
            return tables; // the deepest-reached terminal with tables wins (deterministic, presence-guarded).
        }
        return tables;
    }

    private List<TraceHop> coveringTests(String handlerId) {
        List<TraceHop> tests = new ArrayList<>();
        TraceCoverage.appendCoveringTests(tests, new LinkedHashSet<>(), handlerId, testCoverage, lookup);
        return tests;
    }

    // ----------------------------------------------------------------- helpers

    private String targetKind(String artifactId) {
        return lookup.apply(artifactId).map(Artifact::kind)
                .orElseGet(() -> TraceHopFactory.kindOf(artifactId));
    }

    /**
     * Feature 262 (FR-006): build the ADDITIVE typed-terminal payload for the {@code unresolved_handler}
     * diagnostic. Reads the generic {@code engine}/{@code declaredTarget} artifact fields from the unresolved
     * candidates (the FIRST candidate carrying them — deterministic by candidate order, which is sorted by
     * id). Returns an EMPTY map when no candidate carries either field, so existing kinds (no such fields)
     * produce a byte-identical {@code Map.of()} payload. The {@code engine} alone is included when present
     * even if {@code declaredTarget} is absent (an engine with neither entity-name nor location).
     */
    private Map<String, Object> typedTerminalDetails(List<EntrypointCandidate> candidates) {
        for (EntrypointCandidate candidate : candidates) {
            Artifact entrypoint = snapshot.artifact(candidate.artifactId()).orElse(null);
            if (entrypoint == null) {
                continue;
            }
            // The typed terminal belongs to the DEEPEST reached artifact along the handler chain (for a 2-hop
            // service route whose terminal handled_by is missing, that is the SERVICE entrypoint reached via
            // the join — NOT the route). For a 1-hop service direct trace it is the service itself.
            Artifact terminalArtifact = deepestReachedArtifact(entrypoint);
            Object engine = terminalArtifact.fields().get("engine");
            Object declaredTarget = terminalArtifact.fields().get("declaredTarget");
            if (engine == null && declaredTarget == null) {
                continue;
            }
            java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
            // The resolved (deepest) entrypoint id makes the typed terminal auditable (attributed to the
            // service, not the route, when reached via the join).
            details.put("resolvedEntrypoint", terminalArtifact.id());
            if (engine != null) {
                details.put("engine", String.valueOf(engine));
            }
            if (declaredTarget != null) {
                details.put("declaredTarget", String.valueOf(declaredTarget));
            }
            return details;
        }
        return Map.of();
    }

    /**
     * Walk the entrypoint's handler chain via the deterministic per-hop {@code firstLink}, returning the
     * SNAPSHOT artifact of the DEEPEST node reachable (the last hop whose link existed). When no hop link
     * exists the entrypoint itself is the deepest reached node. Read from the snapshot (full fields), so the
     * typed terminal can read {@code engine}/{@code declaredTarget} off the intermediate service entrypoint
     * even when the route's own terminal handled_by is absent.
     */
    private Artifact deepestReachedArtifact(Artifact entrypoint) {
        List<String> chain = registry.handlerChain(entrypoint.kind());
        Artifact deepest = entrypoint;
        String currentId = entrypoint.id();
        for (String linkType : chain) {
            Link link = firstLink(currentId, linkType);
            if (link == null) {
                break; // chain breaks here → the current node is the deepest reached.
            }
            currentId = link.targetId();
            Artifact next = snapshot.artifact(currentId).orElse(null);
            if (next == null) {
                break;
            }
            deepest = next;
        }
        return deepest;
    }

    /** Raw, unranked mapping members. Never coerce non-strings into HTTP evidence. */
    public static List<?> storedPatterns(Artifact artifact) {
        return artifact.fields().get("urlPatterns") instanceof List<?> list ? java.util.Collections.unmodifiableList(list) : List.of();
    }

    public static List<?> storedMethods(Artifact artifact) {
        return artifact.fields().get("httpMethods") instanceof List<?> list ? java.util.Collections.unmodifiableList(list) : List.of();
    }

    /** Check literal membership without the normalization used for ranking. */
    public static boolean hasLiteralPattern(Artifact artifact, String path) {
        return storedPatterns(artifact).contains(path);
    }

    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                if (item != null) {
                    result.add(String.valueOf(item));
                }
            }
            return result;
        }
        return List.of();
    }

    private record RankedRaw(Artifact artifact, int rank, String reason) {
    }
}
