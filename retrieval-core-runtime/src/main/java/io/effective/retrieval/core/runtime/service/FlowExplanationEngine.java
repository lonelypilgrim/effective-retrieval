package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.graph.snapshot.DefaultWalkPolicy;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowDataStore;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.LexicalLinkTypes;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

final class FlowExplanationEngine {
    private static final String PRODUCER = "core-runtime";

    FlowExplanationResult explain(
            FlowExplanationQuery query,
            GraphSnapshot snapshot,
            Function<String, Optional<Artifact>> artifactLookup,
            GenerationFreshnessState freshnessState,
            String generationId,
            List<Diagnostic> initialDiagnostics
    ) {
        List<Diagnostic> diagnostics = new ArrayList<>(initialDiagnostics == null ? List.of() : initialDiagnostics);
        Traversal traversal = traverse(query, snapshot, diagnostics, generationId);
        if (traversal.accepted().isEmpty() && diagnostics.stream().noneMatch(diagnostic ->
                FlowDiagnosticCodes.CYCLE_DETECTED.equals(diagnostic.code())
                        || FlowDiagnosticCodes.CONFIDENCE_FILTERED.equals(diagnostic.code()))) {
            diagnostics.add(diagnostic(FlowDiagnosticCodes.NO_DOWNSTREAM_FLOW, DiagnosticSeverity.INFO,
                    "No downstream flow was found for " + query.entryArtifactId() + ".",
                    List.of(query.entryArtifactId()), generationId, Map.of()));
        }
        CursorState cursor = decodeCursor(query.cursor(), query, snapshot.graphGenerationId(), generationId);
        diagnostics.addAll(cursor.diagnostics());
        Page page = page(query, traversal.accepted(), cursor.offset(), snapshot, artifactLookup,
                generationId, diagnostics);
        diagnostics.addAll(page.diagnostics());
        // Feature 072 — surface the data stores the FULL traversal reaches, so an agent sees the
        // tables a flow touches without paginating past the depth-2 step flood. Computed from the
        // full accepted set (independent of the current page); appends its own truncation diagnostic.
        List<FlowDataStore> dataStores = dataStoresReached(traversal.accepted(), snapshot, artifactLookup,
                query.controls(), diagnostics, generationId);
        return new FlowExplanationResult(query.entryArtifactId(), generationId, freshnessState,
                summary(page.steps(), page.hasMore()), page.steps(), page.continuation(query, snapshot.graphGenerationId()),
                diagnostics, null, dataStores);
    }

    /**
     * Feature 524 (plan D1) — the whole walk, unpaged: every accepted link materialized as a step, in accepted order,
     * with no cursor, no page or byte cut, and no continuation. Only the trace's downstream section reads it;
     * {@link #explain} keeps paging for every other caller.
     */
    FlowExplanationResult explainComplete(
            FlowExplanationQuery query,
            GraphSnapshot snapshot,
            Function<String, Optional<Artifact>> artifactLookup,
            GenerationFreshnessState freshnessState,
            String generationId,
            List<Diagnostic> initialDiagnostics
    ) {
        List<Diagnostic> diagnostics = new ArrayList<>(initialDiagnostics == null ? List.of() : initialDiagnostics);
        Traversal traversal = traverse(query, snapshot, diagnostics, generationId);
        List<FlowStep> steps = new ArrayList<>(traversal.accepted().size());
        for (Accepted accepted : traversal.accepted()) {
            steps.add(step(steps.size() + 1, accepted, snapshot, artifactLookup, generationId, diagnostics));
        }
        return new FlowExplanationResult(query.entryArtifactId(), generationId, freshnessState,
                summary(steps, false), steps, null, diagnostics, null, List.of());
    }

    /** Feature 072 — the data-store artifact kinds treated as flow terminals (core vocabulary). */
    private static final Set<String> DATA_STORE_KINDS = Set.of("db.table");

    private List<FlowDataStore> dataStoresReached(
            List<Accepted> accepted,
            GraphSnapshot snapshot,
            Function<String, Optional<Artifact>> artifactLookup,
            RetrievalControls controls,
            List<Diagnostic> diagnostics,
            String generationId
    ) {
        LinkedHashMap<String, DataStoreAgg> byId = new LinkedHashMap<>();
        for (Accepted a : accepted) {
            Link link = a.link();
            String targetId = link.targetId();
            // Feature 197 (FR-002): snapshot-first over the FULL accepted set (the measured
            // super-linear driver — one ~4.2 ms getById per edge before this). orElseGet is
            // MANDATORY: Optional.orElse(...) evaluates its argument EAGERLY, which would re-pay
            // every Lucene round-trip while staying byte-identical (the zero-getById counting test
            // makes that a suite failure). No diagnostic at this site, before or after.
            Artifact artifact = snapshot.artifact(targetId)
                    .orElseGet(() -> artifactLookup.apply(targetId).orElse(null));
            if (artifact == null || !DATA_STORE_KINDS.contains(artifact.kind())) {
                continue;
            }
            DataStoreAgg agg = byId.computeIfAbsent(targetId,
                    k -> new DataStoreAgg(artifact.name(), artifact.kind()));
            switch (link.type() == null ? "" : link.type()) {
                case "reads" -> agg.read = true;
                case "writes" -> agg.write = true;
                default -> { /* non-access link reaching a table: no access mode contribution */ }
            }
        }
        List<String> ids = new ArrayList<>(byId.keySet());
        ids.sort(Comparator.naturalOrder());
        int cap = Math.max(1, controls.maxResults());
        List<FlowDataStore> result = new ArrayList<>();
        for (String id : ids) {
            if (result.size() >= cap) {
                break;
            }
            DataStoreAgg agg = byId.get(id);
            result.add(new FlowDataStore(id, agg.name, agg.kind, agg.accessMode()));
        }
        if (ids.size() > result.size()) {
            diagnostics.add(diagnostic(FlowDiagnosticCodes.DATA_STORES_TRUNCATED, DiagnosticSeverity.INFO,
                    "Data stores reached list was truncated at maxResults.",
                    List.of(), generationId,
                    Map.of("reached", ids.size(), "returned", result.size())));
        }
        return result;
    }

    private static final class DataStoreAgg {
        private final String name;
        private final String kind;
        private boolean read;
        private boolean write;

        DataStoreAgg(String name, String kind) {
            this.name = name;
            this.kind = kind;
        }

        String accessMode() {
            if (read && write) {
                return "both";
            }
            if (read) {
                return "read";
            }
            if (write) {
                return "write";
            }
            return null;
        }
    }

    private Traversal traverse(
            FlowExplanationQuery query,
            GraphSnapshot snapshot,
            List<Diagnostic> diagnostics,
            String generationId
    ) {
        RetrievalControls controls = query.controls();
        ArrayDeque<Candidate> queue = new ArrayDeque<>();
        List<Accepted> accepted = new ArrayList<>();
        Set<String> expandedTargets = new LinkedHashSet<>();
        int confidenceFiltered = 0;
        int cycles = 0;

        queue.addLast(new Candidate(query.entryArtifactId(), List.of(query.entryArtifactId()), 0));
        while (!queue.isEmpty()) {
            Candidate candidate = queue.removeFirst();
            if (candidate.distance() >= controls.maxDepth()) {
                continue;
            }
            // Feature 055 T019: per-step snapshot.linksFrom(id) replaces the
            // O(E) linksBySource side-map build (FR-004; linksUnboundedScan
            // banned on flow_explain hot path).
            for (Link link : snapshot.linksFrom(candidate.artifactId())) {
                if (!controls.allowedLinkTypes().isEmpty() && !controls.allowedLinkTypes().contains(link.type())) {
                    continue;
                }
                // Feature 287 (FR-020/FR-021 extension): in the UNRESTRICTED branch only, a `lexical.*`
                // edge is excluded unless includeLexical opts in — explain_flow (and traceFromEntrypoint's
                // {calls}-scoped call, which is unaffected since it is never unrestricted) share this
                // engine, so both stay quarantined by the same default-off rule as impact/traverse.
                if (controls.allowedLinkTypes().isEmpty() && !controls.includeLexical()
                        && link.type().startsWith(LexicalLinkTypes.NAMESPACE)) {
                    continue;
                }
                // Feature 490 (W6): likewise unrestricted only, a default-excluded link is not followed.
                if (controls.allowedLinkTypes().isEmpty() && !DefaultWalkPolicy.counts(link, false)) {
                    continue;
                }
                if (link.confidence().weight() < controls.minScore()) {
                    confidenceFiltered++;
                    continue;
                }
                if (candidate.ancestors().contains(link.targetId())) {
                    cycles++;
                    continue;
                }
                Optional<Artifact> targetOpt = snapshot.artifact(link.targetId());
                if (!query.allowedArtifactKinds().isEmpty()
                        && (targetOpt.isEmpty() || !query.allowedArtifactKinds().contains(targetOpt.get().kind()))) {
                    continue;
                }
                int distance = candidate.distance() + 1;
                accepted.add(new Accepted(link, distance));
                if (expandedTargets.add(link.targetId())) {
                    List<String> ancestors = new ArrayList<>(candidate.ancestors());
                    ancestors.add(link.targetId());
                    queue.addLast(new Candidate(link.targetId(), List.copyOf(ancestors), distance));
                }
            }
        }
        if (confidenceFiltered > 0) {
            diagnostics.add(diagnostic(FlowDiagnosticCodes.CONFIDENCE_FILTERED, DiagnosticSeverity.INFO,
                    "One or more links were pruned by the minimum confidence control.",
                    List.of(query.entryArtifactId()), generationId,
                    Map.of("threshold", controls.minScore(), "omittedCount", confidenceFiltered)));
        }
        if (cycles > 0) {
            diagnostics.add(diagnostic(FlowDiagnosticCodes.CYCLE_DETECTED, DiagnosticSeverity.WARN,
                    "A path-local cycle was detected and not expanded.",
                    List.of(query.entryArtifactId()), generationId, Map.of("cycleCount", cycles)));
        }
        return new Traversal(List.copyOf(accepted));
    }

    private Page page(
            FlowExplanationQuery query,
            List<Accepted> accepted,
            int offset,
            GraphSnapshot snapshot,
            Function<String, Optional<Artifact>> artifactLookup,
            String generationId,
            List<Diagnostic> diagnostics
    ) {
        int safeOffset = Math.min(Math.max(0, offset), accepted.size());
        int end = Math.min(accepted.size(), safeOffset + query.controls().maxResults());
        List<FlowStep> steps = new ArrayList<>();
        List<Diagnostic> pageDiagnostics = new ArrayList<>();
        for (int index = safeOffset; index < end; index++) {
            FlowStep step = step(steps.size() + 1, accepted.get(index), snapshot, artifactLookup,
                    generationId, diagnostics);
            steps.add(step);
            while (!steps.isEmpty() && serializedBytes(steps) > query.controls().maxResponseSize()) {
                FlowStep removed = steps.remove(steps.size() - 1);
                end--;
                if (steps.isEmpty()) {
                    pageDiagnostics.add(diagnostic(FlowDiagnosticCodes.RESPONSE_ITEM_EXCEEDS_BOUND,
                            DiagnosticSeverity.WARN, "A single flow step exceeded max_response_size and was skipped.",
                            List.of(removed.artifactId()), generationId,
                            Map.of("offset", safeOffset, "maxResponseSize", query.controls().maxResponseSize())));
                    int nextOffset = Math.min(safeOffset + 1, accepted.size());
                    return new Page(List.of(), nextOffset, nextOffset < accepted.size(), pageDiagnostics);
                }
            }
        }
        boolean hasMore = end < accepted.size();
        if (hasMore) {
            pageDiagnostics.add(diagnostic(FlowDiagnosticCodes.RESPONSE_TRUNCATED, DiagnosticSeverity.INFO,
                    "Flow response was truncated at a step boundary.",
                    List.of(query.entryArtifactId()), generationId,
                    Map.of("nextOffset", end, "acceptedCount", accepted.size())));
        }
        return new Page(List.copyOf(steps), end, hasMore, pageDiagnostics);
    }

    private FlowStep step(
            int order,
            Accepted accepted,
            GraphSnapshot snapshot,
            Function<String, Optional<Artifact>> artifactLookup,
            String generationId,
            List<Diagnostic> diagnostics
    ) {
        Link link = accepted.link();
        // Feature 197 (FR-001, rule (a)): SNAPSHOT-FIRST per paged step — the in-memory snapshot
        // (already cached, 055 T019 O(1) lookup) is the PRIMARY attribute source; the Lucene-side
        // artifactLookup (getArtifact = getById + legacy resolve, ~4.2 ms) is a LAZY fallback
        // consulted ONLY on snapshot-miss (explicit branch — Optional.orElse would evaluate it
        // eagerly and forfeit the win). The flow.missing_artifact_detail WARN re-pins to fire iff
        // BOTH sources miss (truth-table row 4; bytes/emission point unchanged — same message,
        // same per-step position in the MAIN diagnostics list, before the missing_evidence check).
        Optional<Artifact> snapshotDetail = snapshot.artifact(link.targetId());
        Artifact artifact;
        if (snapshotDetail.isPresent()) {
            artifact = snapshotDetail.get();
        } else {
            Optional<Artifact> detail = artifactLookup.apply(link.targetId());
            artifact = detail.orElse(null);
            if (detail.isEmpty()) {
                diagnostics.add(diagnostic(FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL, DiagnosticSeverity.WARN,
                        "Artifact detail was missing; graph snapshot metadata was used.",
                        List.of(link.targetId()), generationId, Map.of("artifactId", link.targetId())));
            }
        }
        String kind = artifact == null ? "unknown" : artifact.kind();
        String displayName = artifact == null ? link.targetId() : artifact.name();
        String qualifiedName = artifact == null ? "" : nullToEmpty(artifact.qualifiedName());
        String role = artifact == null ? "role.unknown" : role(artifact);
        String sourceLocation = artifact == null ? null : artifact.sourceLocation();
        List<Evidence> evidence = link.evidence();
        if (evidence.isEmpty()) {
            diagnostics.add(diagnostic(FlowDiagnosticCodes.MISSING_EVIDENCE, DiagnosticSeverity.WARN,
                    "Link evidence was missing for a traversed flow step.",
                    List.of(link.sourceId(), link.targetId()), generationId, Map.of("linkId", link.id())));
        }
        Confidence confidence = link.confidence();
        // Feature 060 C2 — derive accessMode from the underlying link type. The
        // engine itself is link-type-agnostic; this is a per-step projection so
        // data-store hops in the response carry their read/write classification
        // without the agent parsing link types. "both" is RESERVED for a future
        // single-step aggregation variant (data-model R2) — distinct read and
        // write steps each keep their own accessMode.
        String accessMode = switch (link.type() == null ? "" : link.type()) {
            case "reads" -> "read";
            case "writes" -> "write";
            default -> null;
        };
        return new FlowStep(order, accepted.distance(), link.sourceId(), link.targetId(), kind, displayName,
                qualifiedName, role, link.id(), link.type(), confidence, confidence == null ? 0.0 : confidence.weight(),
                link.reason(), link.producer(), link.generationId(), sourceLocation, evidence, accessMode);
    }

    private CursorState decodeCursor(String cursor, FlowExplanationQuery query, String graphGenerationId,
                                     String generationId) {
        if (cursor == null) {
            return new CursorState(0, List.of());
        }
        try {
            String decoded = new String(Base64.getDecoder().decode(cursor), StandardCharsets.UTF_8);
            String[] parts = decoded.split("\\|", 3);
            if (parts.length != 3 || !parts[0].equals(graphGenerationId) || !parts[1].equals(fingerprint(query))) {
                throw new IllegalArgumentException("cursor does not match generation or controls");
            }
            int offset = Integer.parseInt(parts[2]);
            if (offset < 0) {
                throw new IllegalArgumentException("offset must be non-negative");
            }
            return new CursorState(offset, List.of());
        } catch (RuntimeException ex) {
            return new CursorState(0, List.of(diagnostic(FlowDiagnosticCodes.INVALID_CURSOR, DiagnosticSeverity.WARN,
                    "Flow cursor is invalid or stale; returning the first page.",
                    List.of(query.entryArtifactId()), generationId, Map.of())));
        }
    }

    private String encodeCursor(FlowExplanationQuery query, String graphGenerationId, int offset) {
        return Base64.getEncoder().encodeToString((graphGenerationId + "|" + fingerprint(query) + "|" + offset)
                .getBytes(StandardCharsets.UTF_8));
    }

    private String fingerprint(FlowExplanationQuery query) {
        RetrievalControls controls = query.controls();
        return Integer.toUnsignedString(java.util.Objects.hash(query.entryArtifactId(), controls.minScore(),
                controls.maxResults(), controls.maxResponseSize(), controls.maxHops(), controls.maxDepth(),
                controls.allowedLinkTypes(), query.allowedArtifactKinds()));
    }

    private String role(Artifact artifact) {
        Object role = artifact.fields().get("architecturalRole");
        return role == null || String.valueOf(role).isBlank() ? "role.unknown" : String.valueOf(role).trim();
    }

    private int serializedBytes(List<FlowStep> steps) {
        int bytes = 2;
        for (FlowStep step : steps) {
            bytes += step.sourceArtifactId().length()
                    + step.artifactId().length()
                    + step.artifactKind().length()
                    + step.displayName().length()
                    + step.qualifiedName().length()
                    + step.architecturalRole().length()
                    + step.linkId().length()
                    + step.linkType().length()
                    + step.producer().length()
                    + step.generationId().length()
                    + (step.sourceLocation() == null ? 0 : step.sourceLocation().length())
                    + step.evidence().size() * 64
                    + 160;
        }
        return bytes;
    }

    private String summary(List<FlowStep> steps, boolean hasMore) {
        return steps.size() + " flow step(s)" + (hasMore ? "; more steps available" : "");
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private Diagnostic diagnostic(
            String code,
            DiagnosticSeverity severity,
            String message,
            List<String> affectedArtifactIds,
            String generationId,
            Map<String, Object> details
    ) {
        return new Diagnostic(code, severity, message, affectedArtifactIds, null, List.of(),
                "Inspect the flow request, controls, index freshness, or graph snapshot.",
                generationId == null || generationId.isBlank() ? "not-indexed" : generationId, PRODUCER, details);
    }

    private record Candidate(String artifactId, List<String> ancestors, int distance) {
    }

    private record Accepted(Link link, int distance) {
    }

    private record Traversal(List<Accepted> accepted) {
    }

    private record CursorState(int offset, List<Diagnostic> diagnostics) {
    }

    private record Page(List<FlowStep> steps, int nextOffset, boolean hasMore, List<Diagnostic> diagnostics) {
        private ContinuationMetadata continuation(FlowExplanationQuery query, String graphGenerationId) {
            if (!hasMore) {
                return null;
            }
            FlowExplanationEngine engine = new FlowExplanationEngine();
            String cursor = engine.encodeCursor(query, graphGenerationId, nextOffset);
            return new ContinuationMetadata(cursor, nextOffset,
                    "explain flow " + query.entryArtifactId() + " --cursor " + cursor,
                    List.of("lower max_depth", "filter artifact kinds", "filter link types", "raise min_score"),
                    true, List.of(FlowDiagnosticCodes.RESPONSE_TRUNCATED));
        }
    }
}
