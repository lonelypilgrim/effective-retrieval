package io.effective.retrieval.core.runtime.smells;

import io.effective.retrieval.graph.snapshot.DefaultWalkPolicy;
import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.review.ArchitectureSection.HubFact;
import io.effective.retrieval.core.api.model.review.ArchitectureSection.InstabilityFact;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellEvidence;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.review.ArchitectureFactsIndex;
import io.effective.retrieval.core.runtime.schema.EdgeTypeDescriptor;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedReadModel;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.graph.snapshot.ImpactTraversalResult;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Feature 236 (FR-002/FR-003/FR-003b): the bounded, deterministic project-wide (or scoped) structural-smell
 * composer. Builds the shared {@link ArchitectureFactsIndex} ONCE per call and INDEPENDENTLY composes its
 * accessors ({@code cycle}/{@code hub}/{@code instability}) into typed {@link SmellFinding}s — the 225
 * {@code ReviewSmellDetector} + its review-packet path are left fully intact (FR-008 Option B; the small
 * shared-accessor overlap is the accepted, documented trade-off).
 *
 * <p>Three dependency-structure kinds: {@code dependency.cycle} (per cyclic module; structural cycle-path
 * evidence), {@code dependency.hub} (per top-degree hub artifact; fanIn/fanOut), {@code dependency.unstable}
 * (relative top-K by Martin instability among depended-upon modules, {@code afferent>=1}, with transparency
 * metrics; tie-break module id ASC). Deterministic ordering: kind precedence cycle&rarr;unstable&rarr;hub,
 * then severityBand DESC, then smellId ASC. Bounded: top-K {@code maxFindings} + honest {@code omittedCount}
 * + a deterministic offset {@code cursor}. {@code snapshot==null} &rarr; not_indexed; loaded-but-empty
 * &rarr; honest empty success (235). O(V+E); no {@code linksUnboundedScan}.
 *
 * <p>Feature 268 adds three increment-3 detectors ({@code coverage.untested-impact}, {@code link.dangling},
 * {@code artifact.orphan}), the P1 artifact-scope roll-up ({@link #rollUpMatches}, shared with fix-context
 * injection), and P3 worst-of confidence calibration for the new kinds. The increment-2 trio stays
 * byte-identical (parity oracle).
 */
public final class GraphSmellService {

    public static final String KIND_CYCLE = "dependency.cycle";
    public static final String KIND_HUB = "dependency.hub";
    public static final String KIND_UNSTABLE = "dependency.unstable";

    // ===== Feature 268: increment-3 detector kinds (additive, namespaced) =====
    public static final String KIND_UNTESTED_IMPACT = "coverage.untested-impact";
    public static final String KIND_DANGLING = "link.dangling";
    public static final String KIND_ORPHAN = "artifact.orphan";

    /**
     * Feature 268 (FR-008/FR-013): the single tested high-impact threshold for {@code coverage.untested-impact}.
     * A node is flagged when its reverse-impact count is {@code >=} this value (INCLUSIVE) AND it has zero
     * covering tests. Mirrors the {@code find_unreferenced} {@code 0.5} single-tested-constant precedent.
     * Initial value 25 — comfortably above typical method fan-in, mirroring the {@code HUB_TOP_N=25} scale;
     * retunable in the OpenMRS scorecard. The CONTRACT is "one tested constant, inclusive boundary".
     */
    public static final int UNTESTED_IMPACT_MIN_COUNT = 25;

    /** FR-003: the named relative-top-K constant for {@code dependency.unstable} (profile-config deferred). */
    public static final int UNSTABLE_TOP_K = 10;
    public static final int DEFAULT_MAX_FINDINGS = 50;

    // ===== Feature 268: stable dangling diagnostic codes (contract §diagnostics) =====
    public static final String DANGLING_NO_OPT_IN = "detect_smells.dangling.no_opt_in";
    public static final String DANGLING_DROPPED_SET_UNAVAILABLE = "detect_smells.dangling.dropped_set_unavailable";

    /** Feature 268 (FR-010): the per-finding evidence / droppedTargetIds cap (reuses the existing finding cap). */
    static final int EVIDENCE_CAP = 50;

    private static final String UNSTABLE_SELECTION_RULE = "top-K-by-instability-among-depended-upon-modules";
    private static final String PRODUCER = "graph-smell-service";
    private static final String LINK_TYPE_PREFIX = "linkType:";

    private static final String KIND_JAVA_CLASS = "java.class";
    private static final String KIND_JAVA_METHOD = "java.method";

    // Feature 268: the impact depth for coverage.untested-impact REUSES the default impact depth (no new
    // depth constant) — the SAME depth the equivalence oracle's per-node findImpacted uses (FR-009).
    private static final int UNTESTED_IMPACT_DEPTH = RetrievalControls.defaults().maxDepth();

    /** Fixed total order over all SIX kinds; the increment-2 trio's relative order is unchanged (parity). */
    private static final List<String> KIND_PRECEDENCE =
            List.of(KIND_CYCLE, KIND_UNSTABLE, KIND_HUB, KIND_UNTESTED_IMPACT, KIND_DANGLING, KIND_ORPHAN);

    private final GraphTraversalService graphTraversal = new GraphTraversalService();
    private final TestCoverageReadModel coverageOracle = new TestCoverageReadModel();

    /** Back-compat 3-arg path (no registries): the increment-3 detectors run with EMPTY registries. */
    public DetectSmellsResult detectSmells(GraphSnapshot snapshot, String freshness, DetectSmellsRequest request) {
        return detectSmells(snapshot, freshness, request, null, null);
    }

    public DetectSmellsResult detectSmells(GraphSnapshot snapshot, String freshness, DetectSmellsRequest request,
                                           EdgeTypeRegistry edgeTypeRegistry,
                                           EntrypointKindRegistry entrypointKindRegistry) {
        if (snapshot == null) {
            return DetectSmellsResult.notIndexed();
        }
        DetectSmellsRequest req = request == null ? DetectSmellsRequest.wholeProject() : request;
        Map<String, Object> scopeEcho = buildScopeEcho(req);

        // Loaded-but-empty → honest empty success (235): no artifacts → no facts → zero findings.
        if (snapshot.artifactCount() == 0) {
            return emptyOk(snapshot, freshness, scopeEcho);
        }

        EntrypointKindRegistry entrypointKinds = entrypointKindRegistry == null
                ? EntrypointKindRegistry.empty() : entrypointKindRegistry;

        ArchitectureFactsIndex facts = ArchitectureFactsIndex.of(snapshot);

        List<SmellFinding> all = new ArrayList<>();
        all.addAll(cycleFindings(snapshot, facts));
        all.addAll(unstableFindings(snapshot, facts));
        all.addAll(hubFindings(snapshot, facts));

        // Feature 268 increment-3 detectors. The dangling detector also emits diagnostics.
        List<Diagnostic> diagnostics = new ArrayList<>();
        all.addAll(untestedImpactFindings(snapshot));
        all.addAll(danglingFindings(snapshot, edgeTypeRegistry, diagnostics));
        all.addAll(orphanFindings(snapshot, entrypointKinds));

        // Filters: scope → smellKinds → minConfidence (all BEFORE pagination so omittedCount is honest).
        List<SmellFinding> filtered = new ArrayList<>();
        for (SmellFinding f : all) {
            if (!matchesScope(snapshot, req.scope(), f)) {
                continue;
            }
            if (!req.smellKinds().isEmpty() && !req.smellKinds().contains(f.smellKind())) {
                continue;
            }
            if (req.minConfidence() != null && belowFloor(f.confidence(), req.minConfidence())) {
                continue;
            }
            filtered.add(f);
        }
        filtered.sort(ORDERING);

        // Bounded top-K with a deterministic offset cursor + honest omittedCount.
        int offset = SmellCursor.decode(req.cursor());
        int max = req.maxFindings() == null || req.maxFindings() <= 0 ? DEFAULT_MAX_FINDINGS : req.maxFindings();
        int from = Math.min(offset, filtered.size());
        int to = Math.min(from + max, filtered.size());
        List<SmellFinding> page = new ArrayList<>(filtered.subList(from, to));
        int omitted = filtered.size() - to;
        String nextCursor = omitted > 0 ? SmellCursor.encode(to) : null;

        return new DetectSmellsResult(DetectSmellsResult.STATUS_OK, snapshot.artifactGenerationId(),
                snapshot.graphGenerationId(), freshness, scopeEcho, page, page.size(), omitted, nextCursor,
                List.copyOf(diagnostics), confidenceOver(page));
    }

    // ===== detectors =====

    private List<SmellFinding> cycleFindings(GraphSnapshot snapshot, ArchitectureFactsIndex facts) {
        List<SmellFinding> out = new ArrayList<>();
        for (String modulePath : facts.moduleNodePaths()) {
            ArchitectureFactsIndex.CycleResult cycle = facts.cycle(modulePath);
            if (!cycle.cyclic()) {
                continue;
            }
            String pathText = String.join(" -> ", cycle.path());
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("cycleSize", cycle.path().size()); // start→…→start (the closing repeat counts).
            metrics.put("truncated", cycle.truncated());
            String explanation = "Module '" + modulePath + "' participates in a dependency cycle (" + pathText
                    + "). Cycles couple modules bidirectionally and block independent build/release; break the "
                    + "back-edge. Module-scoped structural smell (no single source line).";
            out.add(SmellFinding.of(KIND_CYCLE, List.of(modulePath),
                    List.of(SmellEvidence.structural(pathText)), metrics,
                    moduleConfidence(snapshot, facts, modulePath), "warning", explanation,
                    List.of("describe_artifact_structure@artifactId=" + moduleArtifactId(snapshot, modulePath))));
        }
        return out;
    }

    private List<SmellFinding> hubFindings(GraphSnapshot snapshot, ArchitectureFactsIndex facts) {
        List<SmellFinding> out = new ArrayList<>();
        for (String artifactId : facts.hubIds()) {
            HubFact hub = facts.hub(snapshot, artifactId);
            if (!hub.isHub()) {
                continue;
            }
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("fanIn", hub.afferent());
            metrics.put("fanOut", hub.efferent());
            String explanation = "Artifact '" + artifactId + "' is a dependency hub (top-by-degree): "
                    + hub.afferent() + " incoming and " + hub.efferent() + " outgoing edges. High coupling is a "
                    + "maintainability attention hint, not a defect.";
            out.add(SmellFinding.of(KIND_HUB, List.of(artifactId), hubEvidence(snapshot, artifactId), metrics,
                    edgeConfidence(snapshot, artifactId), "info", explanation,
                    List.of("impact@artifactId=" + artifactId, "get_artifact@artifactId=" + artifactId)));
        }
        return out;
    }

    private List<SmellFinding> unstableFindings(GraphSnapshot snapshot, ArchitectureFactsIndex facts) {
        // Candidates: depended-upon modules (afferent>=1) with a defined instability.
        record Candidate(String modulePath, double instability) {
        }
        List<Candidate> candidates = new ArrayList<>();
        for (String modulePath : facts.moduleNodePaths()) {
            InstabilityFact fact = facts.instability(modulePath);
            if (fact != null && fact.ca() >= 1) {
                candidates.add(new Candidate(modulePath, fact.value()));
            }
        }
        // Rank by instability DESC, tie-break module id ASC (FR-003 determinism).
        candidates.sort(Comparator.comparingDouble(Candidate::instability).reversed()
                .thenComparing(Candidate::modulePath));
        int candidateCount = candidates.size();
        int k = UNSTABLE_TOP_K;
        List<SmellFinding> out = new ArrayList<>();
        for (int i = 0; i < candidates.size() && i < k; i++) {
            Candidate c = candidates.get(i);
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("instability", c.instability());
            metrics.put("selectionRule", UNSTABLE_SELECTION_RULE);
            metrics.put("rankPosition", i + 1);
            metrics.put("candidateCount", candidateCount);
            metrics.put("k", k);
            String explanation = "Module '" + c.modulePath() + "' is among the top-" + k + " most UNSTABLE "
                    + "depended-upon modules (Martin instability I=" + c.instability() + ", rank " + (i + 1)
                    + " of " + candidateCount + " depended-upon candidates; " + UNSTABLE_SELECTION_RULE
                    + "). A highly-unstable module that others depend on is a change-risk amplifier. "
                    + "Module-scoped structural smell (no single source line).";
            out.add(SmellFinding.of(KIND_UNSTABLE, List.of(c.modulePath()),
                    List.of(SmellEvidence.structural("instability I=" + c.instability() + " (rank " + (i + 1)
                            + "/" + candidateCount + ")")),
                    metrics, moduleConfidence(snapshot, facts, c.modulePath()), "warning", explanation,
                    List.of("describe_artifact_structure@artifactId="
                            + moduleArtifactId(snapshot, c.modulePath()))));
        }
        return out;
    }

    // ===== Feature 268: coverage.untested-impact =====

    /**
     * FR-008/FR-009/FR-012b: flag a {@code java.class}/{@code java.method} node whose reverse-impact count
     * (via {@link GraphTraversalService#findImpacted} at the default impact depth) is {@code >=}
     * {@link #UNTESTED_IMPACT_MIN_COUNT} AND whose covering-test count is zero (the 207 coverage oracle).
     * Worst-of confidence is keyed to DIRECT inbound edges; zero-direct-inbound falls back to the subject's
     * own confidence. Subject-declaration evidence; band {@code "warning"}.
     */
    private List<SmellFinding> untestedImpactFindings(GraphSnapshot snapshot) {
        List<SmellFinding> out = new ArrayList<>();
        for (Artifact artifact : snapshot.artifacts()) {
            String kind = artifact.kind();
            if (!KIND_JAVA_CLASS.equals(kind) && !KIND_JAVA_METHOD.equals(kind)) {
                continue; // FR-008: the coverage read model only answers class/method.
            }
            String id = artifact.id();
            // Cheap O(1)-amortized pre-gate: a node with ZERO direct inbound edges has reverse-impact 0, far
            // below the threshold, so skip the bounded BFS entirely (prunes all leaves; never changes the
            // count for a flagged node). The reverse-impact COUNT itself reuses findImpacted at the default
            // impact depth (FR-009 equivalence oracle), restricted to the class/method candidate domain.
            if (!hasCountedLink(snapshot.linksTo(id))) {
                continue; // Feature 490 (L4): a default-excluded link is no inbound edge of the walk either.
            }
            ImpactTraversalResult impact = graphTraversal.findImpacted(snapshot, id, UNTESTED_IMPACT_DEPTH);
            int impactCount = impact.hops().size();
            if (impactCount < UNTESTED_IMPACT_MIN_COUNT) {
                continue;
            }
            CoverageSplit coverage = coveringTestSplit(snapshot, id);
            if (coverage.callEvidence() != 0) {
                continue; // 334 FR-006: a test REACHES it by call evidence. A name match does not.
            }
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("impactCount", impactCount);
            metrics.put("callEvidenceTests", coverage.callEvidence());
            metrics.put("namingOnlyTests", coverage.namingOnly());
            metrics.put("coveringTests", coverage.total());
            metrics.put("coveringTestsTruncated", coverage.truncated());
            metrics.put("threshold", UNTESTED_IMPACT_MIN_COUNT);
            // 334 FR-005: the pre-334 sentence said "zero covering tests", which is FALSE of an artifact
            // covered by name matches — the exact case this detector used to SILENCE. The claim the finding
            // makes is about call evidence, so the text must say that, and must report the name matches so
            // the agent can judge them rather than be told they do not exist.
            //
            // The counts come from a BOUNDED entry set (the coverage view caps entries), so when that cap
            // fired they are lower bounds and the prose says "at least" — reporting a capped 99 as if it
            // were 125 would be the same species of false statement this feature exists to remove. The GATE
            // is unaffected: call-evidence entries sort ahead of the cap, so a zero is a true zero.
            String namingClause = coverage.namingOnly() == 0 ? ""
                    : " " + (coverage.truncated() ? "At least " : "") + coverage.namingOnly()
                            + " covering test(s) match by name only (naming-only), which is a lead, not "
                            + "verification.";
            String explanation = "Artifact '" + id + "' has a wide reverse-impact (" + impactCount
                    + " transitive dependents, threshold " + UNTESTED_IMPACT_MIN_COUNT + ") and NO test that "
                    + "reaches it by call evidence: a change here ripples widely and no test exercises it."
                    + namingClause;
            out.add(SmellFinding.of(KIND_UNTESTED_IMPACT, List.of(id), declarationEvidence(snapshot, id), metrics,
                    untestedImpactConfidence(snapshot, artifact), "warning", explanation,
                    List.of("impact@artifactId=" + id, "assemble_fix_context@subject=" + id)));
        }
        return out;
    }

    /**
     * Feature 334 (FR-001/FR-003): the subject's covering tests split by EVIDENCE KIND.
     *
     * <p>This used to return {@code view.entries().size()} — tier-blind — while the very view it fetched
     * already carried the split on {@code notes()}. One {@code FooTest → Foo} name match therefore silenced
     * the finding on a node with 255 transitive dependents and not one test that executes it. Measured on
     * four real corpora before this feature was specified: 153 such artifacts
     * ({@code docs/analysis/2026-08-13-coverage-tier-blind-incidence.md}).
     *
     * <p><b>Why the count is sound under the entry cap.</b> {@code Notes} is computed over the CAPPED entry
     * list ({@code TestCoverageReadModel:350-357}), but {@code ENTRY_ORDER} sorts call-evidence entries
     * ahead of naming-only ones ({@code :347}, {@code :478-485}) BEFORE the cap is applied, so call-evidence
     * entries occupy a prefix: if any exists, one survives any cap ≥ 1. Hence
     * {@code callEvidenceCount == 0} over the capped list is a sound zero over the full list. That
     * cross-class invariant is pinned by {@code CoverageEntryOrderInvariantTest}.
     */
    private CoverageSplit coveringTestSplit(GraphSnapshot snapshot, String id) {
        TestCoverageView view = coverageOracle.coverage(snapshot, id);
        // Defensive: unreachable from this detector's candidate domain (subjects come from artifacts() and
        // are java.class/java.method, so coverage() cannot answer not_indexed). A non-ok view means "no
        // covering tests of either kind", never "covered".
        if (!TestCoverageView.STATUS_OK.equals(view.status()) || view.notes() == null) {
            return new CoverageSplit(0, 0, false);
        }
        return new CoverageSplit(view.notes().callEvidenceCount(), view.notes().namingOnlyCount(),
                view.truncated());
    }

    /**
     * Feature 334: covering tests that REACH the subject vs those that merely share its name.
     *
     * <p>{@code truncated} propagates the coverage view's own entry cap. The counts are therefore counts
     * over a BOUNDED entry set — lower bounds when the cap fired, exact otherwise — and every surface that
     * prints them says so. The GATE does not depend on this: call-evidence entries sort ahead of the cap,
     * so {@code callEvidence == 0} is a true zero either way.
     */
    private record CoverageSplit(int callEvidence, int namingOnly, boolean truncated) {
        int total() {
            return callEvidence + namingOnly;
        }
    }

    /** FR-012b: worst-of the subject's DIRECT inbound edges; fall back to the artifact's own confidence. */
    private static Confidence untestedImpactConfidence(GraphSnapshot snapshot, Artifact artifact) {
        List<Confidence> confidences = new ArrayList<>();
        for (Link link : snapshot.linksTo(artifact.id())) {
            if (link.confidence() != null) {
                confidences.add(link.confidence());
            }
        }
        if (confidences.isEmpty()) {
            return artifactConfidence(artifact); // transitive-only impact (zero direct inbound) → own confidence.
        }
        return worstOf(confidences);
    }

    // ===== Feature 268: link.dangling =====

    /**
     * FR-010/FR-011/FR-012b: surface dropped links of an OPTED-IN link type. ONE finding per
     * {@code (sourceId, linkType)}, subjects {@code [sourceId, "linkType:"+type]}; aggregated sorted
     * {@code droppedTargetIds} (capped + truncation flag) + true {@code droppedCount}; ordered evidence
     * list; worst-of across ALL constituent dropped links; band {@code "warning"}. Emits
     * {@code dropped_set_unavailable} when the snapshot does not capture drops and {@code no_opt_in} when no
     * link type opted into dangling-detection (so a silent zero is observable).
     */
    private List<SmellFinding> danglingFindings(GraphSnapshot snapshot, EdgeTypeRegistry registry,
                                                List<Diagnostic> diagnostics) {
        if (!snapshot.hasDroppedLinkCapture()) {
            diagnostics.add(diagnostic(DANGLING_DROPPED_SET_UNAVAILABLE, snapshot,
                    "The graph snapshot retains no dropped-link set; link.dangling cannot run.",
                    "Re-index with a snapshot backend that captures the dropped-link set."));
            return List.of();
        }
        boolean anyOptIn = registry != null && registry.all().stream()
                .anyMatch(EdgeTypeDescriptor::reportWhenDropped);
        if (!anyOptIn) {
            diagnostics.add(diagnostic(DANGLING_NO_OPT_IN, snapshot,
                    "No link type opted into dangling-detection (reportWhenDropped=true); link.dangling "
                            + "reports nothing by construction.",
                    "Declare reportWhenDropped=true on a structurally-meaningful link type to surface its drops."));
            return List.of();
        }

        // Group opted-in drops by (sourceId, type), preserving builder order within a group (deterministic).
        Map<String, List<Link>> grouped = new TreeMap<>();
        for (Link link : snapshot.droppedLinks()) {
            if (!isOptedIn(registry, link.type())) {
                continue; // FR-010: the benign bulk (unmarked types) is NOT reported.
            }
            String key = link.sourceId() + "\0" + link.type();
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(link);
        }

        List<SmellFinding> out = new ArrayList<>();
        for (List<Link> group : grouped.values()) {
            Link first = group.get(0);
            String sourceId = first.sourceId();
            String type = first.type();

            // Sort constituent drops by target id ascending (deterministic evidence + droppedTargetIds).
            List<Link> sortedDrops = new ArrayList<>(group);
            sortedDrops.sort(Comparator.comparing(Link::targetId));

            List<String> allTargetIds = new ArrayList<>();
            List<Confidence> confidences = new ArrayList<>();
            List<SmellEvidence> evidence = new ArrayList<>();
            for (Link drop : sortedDrops) {
                allTargetIds.add(drop.targetId());
                if (drop.confidence() != null) {
                    confidences.add(drop.confidence());
                }
            }
            int droppedCount = allTargetIds.size();
            boolean truncated = droppedCount > EVIDENCE_CAP;
            List<String> boundedTargetIds = truncated ? new ArrayList<>(allTargetIds.subList(0, EVIDENCE_CAP))
                    : allTargetIds;
            // Evidence list bounded to the same cap, ordered by droppedTargetIds ascending.
            for (int i = 0; i < sortedDrops.size() && i < EVIDENCE_CAP; i++) {
                evidence.add(dropEvidence(sortedDrops.get(i)));
            }

            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("linkType", type);
            metrics.put("droppedTargetIds", List.copyOf(boundedTargetIds));
            metrics.put("droppedCount", droppedCount);
            metrics.put("droppedTargetIdsTruncated", truncated);
            String explanation = "Source '" + sourceId + "' has " + droppedCount + " dropped '" + type
                    + "' link(s) whose target is absent from the snapshot — an unresolved cross-reference of a "
                    + "link type marked structurally meaningful (reportWhenDropped).";
            out.add(SmellFinding.of(KIND_DANGLING, List.of(sourceId, LINK_TYPE_PREFIX + type), evidence, metrics,
                    worstOf(confidences), "warning", explanation,
                    List.of("get_artifact@artifactId=" + sourceId)));
        }
        return out;
    }

    private static boolean isOptedIn(EdgeTypeRegistry registry, String type) {
        if (registry == null) {
            return false;
        }
        return registry.lookup(type).map(EdgeTypeDescriptor::reportWhenDropped).orElse(false);
    }

    private static SmellEvidence dropEvidence(Link link) {
        for (Evidence ev : link.evidence()) {
            if (ev.sourcePath() != null && !ev.sourcePath().isBlank()
                    && ev.lineStart() != null && ev.lineEnd() != null) {
                return SmellEvidence.source(ev.sourcePath(), ev.lineStart(), ev.lineEnd());
            }
        }
        return SmellEvidence.structural("dropped link '" + link.type() + "' " + link.sourceId() + " -> "
                + link.targetId() + " (no resolvable source line)");
    }

    // ===== Feature 268: artifact.orphan =====

    /**
     * FR-012/FR-012b: flag zero-inbound artifacts ({@code snapshot.linksTo(id)} empty), EXCLUDING any
     * artifact that is a registered entrypoint kind OR {@code role.entry} (reusing the EXISTING
     * {@link FindUnreferencedReadModel#isEntrypointOrRoot} exclusion — Principle I, no new framework list).
     * Worst-of confidence is the artifact's own confidence + any confidence-bearing role provenance; band
     * {@code "info"}.
     */
    /** Feature 490 (L3, L4): any link that counts as a reference, per {@link DefaultWalkPolicy}. */
    private static boolean hasCountedLink(Iterable<Link> links) {
        for (Link link : links) {
            if (DefaultWalkPolicy.counts(link, false)) {
                return true;
            }
        }
        return false;
    }

    private List<SmellFinding> orphanFindings(GraphSnapshot snapshot, EntrypointKindRegistry entrypointKinds) {
        List<SmellFinding> out = new ArrayList<>();
        for (Artifact artifact : snapshot.artifacts()) {
            String id = artifact.id();
            if (hasCountedLink(snapshot.linksTo(id))) {
                continue; // has inbound references → not an orphan (490 L3: default-excluded links do not count).
            }
            if (FindUnreferencedReadModel.isEntrypointOrRoot(artifact, entrypointKinds)) {
                continue; // DSL-wired entrypoint / role.entry → MUST NOT be flagged.
            }
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("kind", artifact.kind());
            metrics.put("inboundCount", 0);
            String explanation = "Artifact '" + id + "' (kind " + artifact.kind() + ") has zero inbound "
                    + "references and is neither a registered entrypoint kind nor role.entry: it may be dead "
                    + "code, or an unresolved-link candidate (the confidence band reflects which).";
            out.add(SmellFinding.of(KIND_ORPHAN, List.of(id), declarationEvidence(snapshot, id), metrics,
                    orphanConfidence(artifact), "info", explanation,
                    List.of("get_artifact@artifactId=" + id)));
        }
        return out;
    }

    /** FR-012b: worst-of (i) the artifact's own confidence and (ii) confidence-bearing role provenance. */
    private static Confidence orphanConfidence(Artifact artifact) {
        List<Confidence> confidences = new ArrayList<>();
        confidences.add(artifactConfidence(artifact));
        Confidence roleConfidence = roleProvenanceConfidence(artifact);
        if (roleConfidence != null) {
            confidences.add(roleConfidence);
        }
        return worstOf(confidences);
    }

    /**
     * The confidence of a confidence-bearing role classification provenance, or {@code null} when the
     * artifact carries no confidence-bearing role classification. The role is recorded in
     * {@code fields()[architecturalRole]}; the classification confidence is recorded in
     * {@code fields()[roleConfidence]} as a {@link Confidence} name when the classifier is confidence-bearing.
     */
    private static Confidence roleProvenanceConfidence(Artifact artifact) {
        Object role = artifact.fields().get(ArchitecturalRole.FIELD);
        if (role == null) {
            return null; // no role classification at all.
        }
        Object conf = artifact.fields().get("roleConfidence");
        if (conf == null) {
            return null; // role present but NOT confidence-bearing → contributes no band (FR-012b).
        }
        try {
            return Confidence.valueOf(conf.toString());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    // ===== ordering: kind precedence, then severityBand DESC, then smellId ASC =====

    private static final Comparator<SmellFinding> ORDERING =
            Comparator.<SmellFinding>comparingInt(f -> KIND_PRECEDENCE.indexOf(f.smellKind()))
                    .thenComparing(Comparator.comparingInt(
                            (SmellFinding f) -> SmellFinding.severityWeight(f.severityBand())).reversed())
                    .thenComparing(SmellFinding::smellId);

    // ===== scope (Feature 268: snapshot-aware artifact-scope roll-up) =====

    private boolean matchesScope(GraphSnapshot snapshot, String scope, SmellFinding finding) {
        if (scope == null || scope.isBlank() || "whole-project".equals(scope.trim())) {
            return true;
        }
        String s = scope.trim();
        if (s.startsWith("artifactId:")) {
            return rollUpMatches(snapshot, s.substring("artifactId:".length()), finding);
        }
        if (s.startsWith("module:")) {
            return finding.subjects().contains(s.substring("module:".length()));
        }
        // Unknown scope form → match nothing (honest empty rather than a silent whole-project fallback).
        return false;
    }

    /**
     * Feature 268 (P1, FR-001..FR-004, FR-003a): the SHARED artifact-scope roll-up predicate used by BOTH
     * {@code detect_smells} filtering and the {@code assemble_fix_context} smell-findings injection. A
     * finding matches {@code scope=artifactId:<id>} when ANY of:
     * <ol>
     *   <li>a RESOLVABLE artifact-id subject of the finding equals {@code <id>} (today's direct match; the
     *       {@code linkType:} token is NOT a resolvable id and is skipped — FR-003a);</li>
     *   <li>{@code <id>} is a {@code java.class} and a resolvable subject is a member method the class
     *       declares (member roll-up via {@code linksFrom}&rarr;{@code declares}&rarr;{@code java.method} —
     *       the feature-207/266 shape; FR-001/FR-004);</li>
     *   <li>a resolvable subject equals the declaring module path of {@code <id>} (class or the method's
     *       declaring class) — the neighborhood roll-up (FR-003).</li>
     * </ol>
     * A {@code java.method} subject rolls up its own findings + the declaring-class module neighborhood ONLY
     * (NO sibling roll-up — FR-002). An id resolving to no artifact, or to a kind that is neither class nor
     * method, matches nothing (FR-007).
     */
    public boolean rollUpMatches(GraphSnapshot snapshot, String id, SmellFinding finding) {
        if (id == null || id.isBlank()) {
            return false;
        }
        Optional<Artifact> subject = snapshot.artifact(id);
        if (subject.isEmpty()) {
            return false; // FR-007: unknown id → match nothing.
        }
        String kind = subject.get().kind();
        // FR-007: only java.class / java.method ids roll up; any other kind matches nothing (NOT a direct
        // subject match — a module/table id used as artifactId is an honest empty, not a whole-project fallback).
        if (!KIND_JAVA_CLASS.equals(kind) && !KIND_JAVA_METHOD.equals(kind)) {
            return false;
        }
        List<String> resolvable = resolvableSubjects(finding);
        if (resolvable.contains(id)) {
            return true; // direct subject match (1) — the class/method is itself a finding subject.
        }
        if (KIND_JAVA_CLASS.equals(kind)) {
            // (2) member roll-up: any resolvable subject that is a declared member method of <id>.
            for (String memberId : declaredMembers(snapshot, id)) {
                if (resolvable.contains(memberId)) {
                    return true;
                }
            }
            // (3) neighborhood roll-up: the class's declaring module path.
            String module = subject.get().module();
            return module != null && !module.isBlank() && resolvable.contains(module);
        }
        if (KIND_JAVA_METHOD.equals(kind)) {
            // FR-002: method scope = own findings (handled by the direct match above) + declaring-class
            // module neighborhood ONLY (no sibling roll-up, no declaring-class-subject roll-up).
            String declaringClassId = declaringClassId(snapshot, id);
            if (declaringClassId == null) {
                String module = subject.get().module();
                return module != null && !module.isBlank() && resolvable.contains(module);
            }
            String module = snapshot.artifact(declaringClassId).map(Artifact::module).orElse(subject.get().module());
            return module != null && !module.isBlank() && resolvable.contains(module);
        }
        return false; // FR-007: non-class/method id → match nothing.
    }

    /** FR-003a: the RESOLVABLE artifact-id subjects of a finding — the {@code linkType:} token is skipped. */
    private static List<String> resolvableSubjects(SmellFinding finding) {
        List<String> out = new ArrayList<>();
        for (String subject : finding.subjects()) {
            if (!subject.startsWith(LINK_TYPE_PREFIX)) {
                out.add(subject);
            }
        }
        return out;
    }

    /** FR-004: the declared member methods of a class (the feature-207/266 declares-edge member union). */
    private static List<String> declaredMembers(GraphSnapshot snapshot, String classId) {
        List<String> out = new ArrayList<>();
        for (Link link : snapshot.linksFrom(classId)) {
            if ("declares".equals(link.type()) && KIND_JAVA_METHOD.equals(targetKind(snapshot, link.targetId()))) {
                out.add(link.targetId());
            }
        }
        return out;
    }

    /** The declaring class of a method via the reverse {@code declares} traversal (mirrors declaringClassId). */
    private static String declaringClassId(GraphSnapshot snapshot, String methodId) {
        for (Link link : snapshot.linksTo(methodId)) {
            if ("declares".equals(link.type()) && KIND_JAVA_CLASS.equals(targetKind(snapshot, link.sourceId()))) {
                return link.sourceId();
            }
        }
        return null;
    }

    private static String targetKind(GraphSnapshot snapshot, String id) {
        return snapshot.artifact(id).map(Artifact::kind).orElse(null);
    }

    // ===== confidence helpers (worst-of underlying links/evidence) =====

    private static boolean belowFloor(Confidence value, Confidence floor) {
        if (value == null) {
            return true;
        }
        // ResponseConfidenceCalculator.rank: lower index = MORE confident (EXACT=0 < INFERRED=1 < HEURISTIC=2).
        // A value is below the floor when it is LESS confident, i.e. its rank is GREATER than the floor's.
        return ResponseConfidenceCalculator.rank(value) > ResponseConfidenceCalculator.rank(floor);
    }

    private static Confidence worstOf(List<Confidence> confidences) {
        if (confidences.isEmpty()) {
            return Confidence.HEURISTIC;
        }
        // Worst-of = the LEAST confident = the GREATEST rank (lower rank = more confident).
        return confidences.stream()
                .max(Comparator.comparingInt(ResponseConfidenceCalculator::rank))
                .orElse(Confidence.HEURISTIC);
    }

    /** The artifact's own confidence read from its DETERMINISTIC first evidence element (no Artifact.confidence). */
    private static Confidence artifactConfidence(Artifact artifact) {
        for (Evidence ev : artifact.evidence()) {
            if (ev.confidence() != null) {
                return ev.confidence();
            }
        }
        return Confidence.HEURISTIC;
    }

    private static Confidence moduleConfidence(GraphSnapshot snapshot, ArchitectureFactsIndex facts,
                                               String modulePath) {
        String id = moduleArtifactId(snapshot, modulePath);
        List<Confidence> confidences = new ArrayList<>();
        if (id != null) {
            for (Link link : snapshot.linksFrom(id)) {
                if ("declares_dependency".equals(link.type()) && link.confidence() != null) {
                    confidences.add(link.confidence());
                }
            }
        }
        return worstOf(confidences);
    }

    private static Confidence edgeConfidence(GraphSnapshot snapshot, String artifactId) {
        List<Confidence> confidences = new ArrayList<>();
        for (Link link : snapshot.linksFrom(artifactId)) {
            if (link.confidence() != null) {
                confidences.add(link.confidence());
            }
        }
        for (Link link : snapshot.linksTo(artifactId)) {
            if (link.confidence() != null) {
                confidences.add(link.confidence());
            }
        }
        return worstOf(confidences);
    }

    private static List<SmellEvidence> hubEvidence(GraphSnapshot snapshot, String artifactId) {
        return declarationEvidence(snapshot, artifactId, "dependency hub artifact '" + artifactId
                + "' (no resolvable source line)");
    }

    /** Subject-declaration source evidence (path + 1-based lines) drawn from the artifact's first evidence. */
    private static List<SmellEvidence> declarationEvidence(GraphSnapshot snapshot, String artifactId) {
        return declarationEvidence(snapshot, artifactId, "artifact '" + artifactId
                + "' (no resolvable source line)");
    }

    private static List<SmellEvidence> declarationEvidence(GraphSnapshot snapshot, String artifactId,
                                                           String structuralFallback) {
        Optional<Artifact> artifact = snapshot.artifact(artifactId);
        if (artifact.isPresent()) {
            for (Evidence ev : artifact.get().evidence()) {
                if (ev.sourcePath() != null && !ev.sourcePath().isBlank()
                        && ev.lineStart() != null && ev.lineEnd() != null) {
                    return List.of(SmellEvidence.source(ev.sourcePath(), ev.lineStart(), ev.lineEnd()));
                }
            }
        }
        return List.of(SmellEvidence.structural(structuralFallback));
    }

    private static String moduleArtifactId(GraphSnapshot snapshot, String modulePath) {
        for (Artifact artifact : snapshot.artifacts()) {
            if ("build.maven.module".equals(artifact.kind()) && modulePath.equals(artifact.module())) {
                return artifact.id();
            }
        }
        return null;
    }

    // ===== envelope + cursor =====

    private static Diagnostic diagnostic(String code, GraphSnapshot snapshot, String message, String action) {
        String gen = snapshot.artifactGenerationId();
        return new Diagnostic(code, DiagnosticSeverity.WARN, message, List.of(), null, List.of(), action,
                gen == null || gen.isBlank() ? "not-indexed" : gen, PRODUCER);
    }

    private static ResponseConfidence confidenceOver(List<SmellFinding> findings) {
        List<Confidence> confidences = new ArrayList<>();
        for (SmellFinding f : findings) {
            if (f.confidence() != null) {
                confidences.add(f.confidence());
            }
        }
        return ResponseConfidenceCalculator.fromConfidences(confidences);
    }

    private DetectSmellsResult emptyOk(GraphSnapshot snapshot, String freshness, Map<String, Object> scopeEcho) {
        return new DetectSmellsResult(DetectSmellsResult.STATUS_OK, snapshot.artifactGenerationId(),
                snapshot.graphGenerationId(), freshness, scopeEcho, List.of(), 0, 0, null,
                List.<Diagnostic>of(), ResponseConfidenceCalculator.fromConfidences(List.of()));
    }

    private static Map<String, Object> buildScopeEcho(DetectSmellsRequest req) {
        Map<String, Object> echo = new LinkedHashMap<>();
        echo.put("scope", req.scope() == null || req.scope().isBlank() ? "whole-project" : req.scope().trim());
        echo.put("smellKinds", req.smellKinds().isEmpty()
                ? List.copyOf(KIND_PRECEDENCE) : sorted(req.smellKinds()));
        echo.put("maxFindings", req.maxFindings() == null || req.maxFindings() <= 0
                ? DEFAULT_MAX_FINDINGS : req.maxFindings());
        if (req.minConfidence() != null) {
            echo.put("minConfidence", req.minConfidence().name());
        }
        return echo;
    }

    private static List<String> sorted(Set<String> values) {
        List<String> list = new ArrayList<>(values);
        list.sort(Comparator.naturalOrder());
        return list;
    }

}
