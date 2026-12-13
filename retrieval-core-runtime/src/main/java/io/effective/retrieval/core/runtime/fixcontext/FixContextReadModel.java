package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingPriority;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingWeights;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskWeights;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskFactProvider;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskFacts;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRuleEngine;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRuleSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Feature 086 — the PURE {@code assemble_fix_context} aggregator. Composes ONE bounded
 * {@link FixContextPacket} for a single {@code java.method} subject by projecting already-persisted graph
 * edges + the feature-118 coverage read model. Mints NO facts, re-runs NO resolver, calls NO LLM, emits NO
 * raw source bodies.
 *
 * <p><b>No I/O, no state.</b> Deterministic: identical snapshot input produces an {@code equals}
 * {@link FixContextPacket} regardless of artifact/link insertion order (every list sorted by an explicit
 * total order with an id/path tie-break).
 *
 * <p><b>Bounded read path (FR-014):</b> reads via {@link GraphSnapshot#artifact},
 * {@link GraphSnapshot#linksFrom}, {@link GraphSnapshot#linksTo} ONLY. {@link GraphSnapshot#linksUnboundedScan()}
 * is NEVER called (audited by a throwing double).
 *
 * <p><b>Plugin-first (FR-015):</b> references ONLY registered namespaced kind/link STRINGS; imports NO
 * {@code io.effective.retrieval.plugin.*} package.
 */
public final class FixContextReadModel {

    // ===== Hard caps (constitution VI) =====
    public static final int MAX_CALLERS = 50;
    public static final int MAX_CALLEES = 50;
    public static final int MAX_CHANGE_FILES = 50;
    public static final int MAX_DONOTTOUCH_FILES = 50;
    /** Feature 268 (FR-017): the per-section cap for the additive scope-filtered smell-findings block. */
    public static final int SMELL_FINDINGS_CAP = 50;

    /** Hard serialized-response ceiling. Mirrors {@code ArchitectureReadModel.RESPONSE_SIZE_CEILING}. */
    public static final int RESPONSE_SIZE_CEILING = 262144;

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    // ===== Registered namespaced STRINGS (plugin-first; no plugin import) =====
    static final String KIND_JAVA_METHOD = "java.method";
    // Feature 266 (US1) — java.class is now an accepted fix-context subject (rolls up to declared members).
    static final String KIND_JAVA_CLASS = "java.class";
    static final String KIND_JAVA_INTERFACE = "java.interface";
    static final String LINK_CALLS = "calls";
    static final String LINK_DECLARES = "declares";

    // Feature 181 — the 153 dataRisk/entrypoint kind/link STRINGS moved with the reads to RiskFactProvider.

    // ===== Link-field keys (feature 084; read as generic Map STRING/Integer values) =====
    static final String FIELD_RESOLUTION_STRATEGY = "resolutionStrategy";
    static final String FIELD_CANDIDATE_COUNT = "candidateCount";

    // ===== Link-field keys (feature 343; same generic-Map STRING read, no plugin import) =====
    static final String FIELD_INVOCATION_FORM = "invocationForm";
    static final String FIELD_TARGET_RESOLUTION = "targetResolution";

    // ===== feature 156 role fallback (FR-011; STRING-only, no plugin import) =====
    static final String FIELD_ARCHITECTURAL_ROLE = "architecturalRole";
    static final String ROLE_UNKNOWN = "role.unknown";

    // ===== Honesty value sets (constitution III) =====
    static final String CONFIDENCE_EXACT = "EXACT";
    // MANUAL carries the same 1.0 weight as EXACT (Confidence.MANUAL): a certain band, NOT uncertain.
    static final String CONFIDENCE_MANUAL = "MANUAL";
    static final String CONFIDENCE_HEURISTIC = "HEURISTIC";
    static final String STRATEGY_DECLARING_CLASS_FALLBACK = "declaring-class-fallback";

    private final TestCoverageReadModel coverageReadModel = new TestCoverageReadModel();
    // Feature 268: the SHARED smell composer (stateless) reused for the scope-filtered fix-context injection.
    private final io.effective.retrieval.core.runtime.smells.GraphSmellService smellService =
            new io.effective.retrieval.core.runtime.smells.GraphSmellService();
    // Feature 268: the SAME registries the production detect_smells path threads, so the injected
    // artifact.orphan exclusion (entrypoint-kind OR role.entry) and link.dangling opt-in are byte-identical
    // between assemble_fix_context and detect_smells. Null on a bare test construction (degrade: empty
    // entrypoint registry ⇒ role.entry-only orphan exclusion; null edge registry ⇒ no dangling opt-in).
    private io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry smellEdgeTypeRegistry;
    private io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry smellEntrypointKindRegistry;

    /** Feature 268 — factory wiring: inject the registries the smell-findings injection shares with detect_smells. */
    public FixContextReadModel withSmellRegistries(
            io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry edgeTypeRegistry,
            io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry entrypointKindRegistry) {
        if (edgeTypeRegistry != null) {
            this.smellEdgeTypeRegistry = edgeTypeRegistry;
        }
        if (entrypointKindRegistry != null) {
            this.smellEntrypointKindRegistry = entrypointKindRegistry;
        }
        return this;
    }
    // Feature 181 — the externalized risk engine: facts (engine Java) + the declarative rule evaluator.
    private final RiskFactProvider riskFactProvider = new RiskFactProvider();
    private final RiskRuleEngine riskRuleEngine = new RiskRuleEngine();
    private final io.effective.retrieval.core.runtime.negative.NegativeConstraintsReadModel negativeReadModel =
            new io.effective.retrieval.core.runtime.negative.NegativeConstraintsReadModel();

    // Feature 167 (C-1/FR-016) — the shared uncertainty composer the PROMOTE derives the packet scalars from.
    private final io.effective.retrieval.core.runtime.uncertainty.UncertaintyReadModel uncertaintyReadModel =
            new io.effective.retrieval.core.runtime.uncertainty.UncertaintyReadModel();

    /**
     * Compose the bounded fix-context packet for {@code subjectId}. Never throws on degenerate inputs.
     *
     * @param snapshot  the active graph snapshot; null/empty → not-indexed envelope
     * @param subjectId the subject artifact id; null/blank/unknown → not-indexed envelope; non-java.method →
     *                  unsupported-kind envelope
     */
    public FixContextPacket assemble(GraphSnapshot snapshot, String subjectId) {
        return assemble(snapshot, subjectId, ChangeRiskWeights.DEFAULT, List.of());
    }

    /**
     * Feature 153-compatible overload — DEFAULT packing weights. The packing selection (FR-002) reorders ONLY
     * truncating neighbor lists; with DEFAULT (neutral role + FR-004 confidence) the result is byte-identical
     * to pre-156 on a non-truncating list.
     */
    public FixContextPacket assemble(GraphSnapshot snapshot, String subjectId, ChangeRiskWeights weights,
                                     List<String> configWarnings) {
        return assemble(snapshot, subjectId, weights, PackingWeights.DEFAULT, configWarnings);
    }

    /**
     * Feature 156 — compose the bounded packet WITH path-aggregated packet prioritization on the caller/callee
     * lists (FR-002). {@code packingWeights} are the query-time-loaded (or DEFAULT) role/confidence basis
     * points; {@code configWarnings} carries BOTH the 153 {@code changeRisk.*} AND the 156 {@code packing.*}
     * CLOSED diagnostic codes the service collected. The {@code packing.*} subset is surfaced inside the
     * truncation-conditional {@code packingEvidence} block (never on a non-truncating section).
     */
    public FixContextPacket assemble(GraphSnapshot snapshot, String subjectId, ChangeRiskWeights weights,
                                     PackingWeights packingWeights, List<String> configWarnings) {
        return assemble(snapshot, subjectId, weights, packingWeights, configWarnings,
                io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig.DEFAULT, List.of());
    }

    /**
     * Feature 166 (FR-001/FR-017) — compose the bounded packet AND the {@code negativeConstraints} block on the
     * ok packet only. {@code negativeConfig} is the query-time-loaded (or DEFAULT) negative-constraints config;
     * {@code negativeWarnings} carries the CLOSED {@code negative.config.*} codes the service collected. The
     * block is ABSENT on any non-ok status (the error envelope carries a null block).
     */
    public FixContextPacket assemble(GraphSnapshot snapshot, String subjectId, ChangeRiskWeights weights,
                                     PackingWeights packingWeights, List<String> configWarnings,
                                     io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig
                                             negativeConfig,
                                     List<String> negativeWarnings) {
        // Feature 181 — the ChangeRiskWeights-only overload builds the all-default rule set carrying the given
        // weights (153 parity: defaults + DEFAULT/overridden weights). The RiskRuleSet overload is the full path.
        return assemble(snapshot, subjectId,
                new RiskRuleSet(io.effective.retrieval.core.runtime.fixcontext.risk.DefaultRiskRules.RULES,
                        weights == null ? ChangeRiskWeights.DEFAULT : weights, RiskRuleSet.DEFAULT_BAND_CUTOFFS),
                packingWeights, configWarnings, negativeConfig, negativeWarnings);
    }

    /**
     * Feature 181 — the deepest overload: compose the packet with an explicit {@link RiskRuleSet} (the
     * externalized risk engine). {@code configWarnings} carries the loader's CLOSED {@code changeRisk.*} +
     * {@code riskRules.*} diagnostic codes (they surface on the risk block).
     */
    public FixContextPacket assemble(GraphSnapshot snapshot, String subjectId, RiskRuleSet riskRuleSet,
                                     PackingWeights packingWeights, List<String> configWarnings,
                                     io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig
                                             negativeConfig,
                                     List<String> negativeWarnings) {
        // Feature 235 (FR-003/FR-003b): only a truly unbound index (snapshot == null) is not_indexed (191 I-A).
        if (snapshot == null) {
            return notIndexed();
        }
        // A present index (incl. loaded-but-empty: artifactCount() == 0) with an unresolved subject id —
        // null/blank or simply not in the graph — is "subject not found in a present index", NOT not_indexed.
        if (subjectId == null || subjectId.isBlank()) {
            return subjectNotFound();
        }
        Optional<Artifact> resolved = snapshot.artifact(subjectId);
        if (resolved.isEmpty()) {
            return subjectNotFound();
        }
        Artifact subjectArtifact = resolved.get();
        // Feature 266 (US1/FR-001/FR-007): the accepted-subject set widens by EXACTLY java.class. A java.class
        // subject rolls up to its declared java.method members (gather-then-truncate); any OTHER kind still
        // returns the unsupported-kind rejection.
        boolean classSubject = KIND_JAVA_CLASS.equals(subjectArtifact.kind());
        if (!KIND_JAVA_METHOD.equals(subjectArtifact.kind()) && !classSubject) {
            return unsupportedKind();
        }

        // FR-002/FR-003 — call-site MULTIPLICITY is the merged link's evidence count (the persisted store
        // dedups links by sourceId|type|targetId and accumulates per-call-site Evidence — verified on the live
        // OpenMRS snapshot; NOT duplicate Neighbor records). Keyed by "<otherId> <confidence>" — the same
        // compound key the selection groups by — and threaded into selection (NOT stored on the Neighbor record,
        // which MUST stay byte-identical; FR-012/SC-009).
        Map<String, Integer> callerMultiplicity = new java.util.HashMap<>();
        Map<String, Integer> calleeMultiplicity = new java.util.HashMap<>();
        String containingTypeId;
        Subject subject;
        List<Neighbor> callerNeighbors;
        List<Neighbor> calleeNeighbors;
        TestCoverageView coverage;
        List<String> likelyChange;
        List<String> doNotTouch;
        io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock uncertaintyBlock;

        if (classSubject) {
            // Feature 266 (US1) — roll the class up to its declared java.method members in the feature-207
            // ENTRY_ORDER, gather each member's per-member sections exactly as the method path does, then merge
            // into ONE global list per section (gather-then-truncate; FR-002a/b/c). The subject block references
            // the class artifact itself (FR-002d); its containingType follows the existing type rule (null/self).
            containingTypeId = declaringTypeId(snapshot, subjectId);
            subject = subject(subjectArtifact, containingTypeId);
            List<String> memberIds = memberMethods(snapshot, subjectId);

            // (1) gather each member's caller/callee neighbors + multiplicity, merging into the global lists.
            List<Neighbor> mergedCallers = new ArrayList<>();
            List<Neighbor> mergedCallees = new ArrayList<>();
            java.util.Set<String> seenCaller = new java.util.HashSet<>();
            java.util.Set<String> seenCallee = new java.util.HashSet<>();
            TreeSet<String> likelySet = new TreeSet<>();
            TreeSet<String> doNotTouchSet = new TreeSet<>();
            for (String memberId : memberIds) {
                Artifact member = snapshot.artifact(memberId).orElse(null);
                if (member == null) {
                    continue;
                }
                Map<String, Integer> memberCallerMult = new java.util.HashMap<>();
                Map<String, Integer> memberCalleeMult = new java.util.HashMap<>();
                List<Neighbor> memberCallers =
                        neighbors(snapshot, snapshot.linksTo(memberId), true, memberCallerMult);
                List<Neighbor> memberCallees =
                        neighbors(snapshot, snapshot.linksFrom(memberId), false, memberCalleeMult);
                // Merge multiplicity by the (targetId, confidence) key — a true call-site SUM across members.
                memberCallerMult.forEach((k, v) -> callerMultiplicity.merge(k, v, Integer::sum));
                memberCalleeMult.forEach((k, v) -> calleeMultiplicity.merge(k, v, Integer::sum));
                // Dedupe by the FULL neighbor record (a caller/callee reached via two members appears once);
                // the higher-confidence instance is kept implicitly because confidence is part of the record
                // identity (a same-target lower-confidence edge is a DISTINCT record retained per the method
                // path's own band-split contract).
                dedupeInto(memberCallers, mergedCallers, seenCaller);
                dedupeInto(memberCallees, mergedCallees, seenCallee);
                // likelyChange/doNotTouch: UNION the per-member file lists (member source + callee sources;
                // containing-type source + caller sources). The containing type for each member is the class,
                // so the class source anchors do-not-touch. The two lists are INDEPENDENT unions — a path may
                // appear in BOTH (e.g. the class source is the subject anchor of likely AND the containing-type
                // anchor of do-not-touch), EXACTLY as the method-subject path already allows (FixContext AC-006:
                // a/Svc.java is in both lists). Applying a cross-list "do-not-touch wins" exclusion would DIVERGE
                // from the method path and break the N=1 equivalence oracle; the spec's FR-002b precedence is
                // therefore realized as the method path's actual anchoring (corrected premise; see plan note).
                likelySet.addAll(likelyChangeFiles(snapshot, member, memberCallees));
                String memberContainingTypeId = declaringTypeId(snapshot, memberId);
                doNotTouchSet.addAll(doNotTouchFiles(snapshot, memberContainingTypeId, memberCallers));
            }
            callerNeighbors = mergedCallers;
            calleeNeighbors = mergedCallees;
            likelyChange = new ArrayList<>(likelySet);
            doNotTouch = new ArrayList<>(doNotTouchSet);
            // coverage: the feature-207 class read model ALREADY unions the declared members' covering tests.
            coverage = coverageReadModel.coverage(snapshot, subjectId);
            // uncertainty: the merged union over the members' calls-neighborhoods (FR-002c; not an average).
            uncertaintyBlock = uncertaintyReadModel.composeForMembers(snapshot, memberIds,
                    io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock.BLOCK_BYTE_BUDGET);
        } else {
            containingTypeId = declaringTypeId(snapshot, subjectId);
            subject = subject(subjectArtifact, containingTypeId);
            callerNeighbors = neighbors(snapshot, snapshot.linksTo(subjectId), true, callerMultiplicity);
            calleeNeighbors = neighbors(snapshot, snapshot.linksFrom(subjectId), false, calleeMultiplicity);
            coverage = coverageReadModel.coverage(snapshot, subjectId);
            likelyChange = likelyChangeFiles(snapshot, subjectArtifact, calleeNeighbors);
            doNotTouch = doNotTouchFiles(snapshot, containingTypeId, callerNeighbors);
            // Feature 167 (C-1/FR-016) — PROMOTE: compose the shared UncertaintyBlock for the calls-neighborhood
            // and DERIVE the strict packet scalars FROM it (single source of truth; no parallel band counting).
            uncertaintyBlock = uncertaintyReadModel.compose(snapshot, subjectArtifact);
        }

        boolean coverageGap = coverage.entries().isEmpty();
        // I-1 (167 remediation): the legacy scalar reports the TRUE unpinned total (pre-cap), NOT the capped
        // list size, so it never under-reports under truncation. heuristicLinkCount is already a true count.
        Uncertainty uncertainty = new Uncertainty(
                uncertaintyBlock.inferredLinkCount(),
                uncertaintyBlock.heuristicLinkCount(),
                uncertaintyBlock.unpinnedTotal(),
                uncertaintyBlock.interfaceDispatchCount());

        // FR-001 — the LAST step before enforceResponseSize: a PURE projection of the state above + 1-2 NEW
        // bounded reads (dataRisk entity/has_risk + the entrypoint amplifier).
        RiskBlock risk = riskBlock(snapshot, subjectId, subjectArtifact, containingTypeId,
                callerNeighbors, calleeNeighbors, coverage, riskRuleSet, configWarnings);

        // FR-002 — the packing codes from the SAME configWarnings list (the service appends both 153 changeRisk
        // and 156 packing codes); only the packing subset is echoed into packingEvidence.
        List<String> packingWarnings = configWarnings.stream()
                .filter(io.effective.retrieval.core.runtime.fixcontext.packing.PackingCodes.CONFIG_WARNING_CODES
                        ::contains)
                .toList();
        Map<String, PackingEvidence> packingEvidence = new LinkedHashMap<>();
        NeighborList callers = selectNeighbors(snapshot, callerNeighbors, "callers", MAX_CALLERS,
                packingWeights, packingWarnings, callerMultiplicity, packingEvidence);
        NeighborList callees = selectNeighbors(snapshot, calleeNeighbors, "callees", MAX_CALLEES,
                packingWeights, packingWarnings, calleeMultiplicity, packingEvidence);
        FileList likely = fileList(likelyChange, "likelyChangeFiles", MAX_CHANGE_FILES);
        FileList dnt = fileList(doNotTouch, "doNotTouchFiles", MAX_DONOTTOUCH_FILES);

        // Feature 155 (FR-015/G6): a bounded FINAL label-derived cross-module projection over the calls
        // caller+callee neighbors. Each neighbor's module is re-read via snapshot.artifact(id) (the Neighbor
        // record drops module). NO moduleDependencyKnown (G2).
        FixContextPacket.CrossModule crossModule = crossModule(snapshot, subjectArtifact,
                callerNeighbors, calleeNeighbors);

        // Feature 166 (FR-001/FR-004/FR-017) — the bounded negativeConstraints block on the ok packet. A PURE
        // projection over already-persisted facts (bounded reads only); absent on every non-ok envelope below.
        io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock negative =
                negativeReadModel.compose(snapshot, subjectArtifact, negativeConfig, negativeWarnings, null);

        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject, callers, callees,
                coverage, coverageGap, likely, dnt, uncertainty, risk, null, crossModule, packingEvidence,
                negative, uncertaintyBlock);
        // Feature 268 (FR-016..FR-018): inject the scope-filtered smell-findings section BEFORE size enforcement
        // so the response-size ceiling accounts for it (the copy-helpers preserve it through truncation). Empty
        // → the canonical ctor normalizes to a null section → byte-identical to pre-feature output.
        packet = withSmellFindings(packet, smellFindingsFor(snapshot, subjectId));
        return enforceResponseSize(packet, snapshot, packingWeights, packingWarnings);
    }

    /**
     * Feature 268 (FR-016/FR-017): the bounded smell-findings section for {@code subjectId}, computed via the
     * SHARED {@link GraphSmellService} scope roll-up ({@code scope=artifactId:<subjectId>}) — the SAME path
     * {@code detect_smells} uses, so the two surfaces agree on smellId/kind/confidence/evidence (T032). Bounded
     * by the section cap; absent (empty) when no scoped finding exists.
     */
    private FixContextPacket.SmellFindingsBlock smellFindingsFor(GraphSnapshot snapshot, String subjectId) {
        io.effective.retrieval.core.api.model.smell.DetectSmellsResult result = smellService.detectSmells(
                snapshot, null,
                new io.effective.retrieval.core.runtime.smells.DetectSmellsRequest(
                        "artifactId:" + subjectId, java.util.Set.of(), SMELL_FINDINGS_CAP, null, null),
                smellEdgeTypeRegistry, smellEntrypointKindRegistry);
        List<FixContextPacket.SmellFindingView> views = new java.util.ArrayList<>();
        for (io.effective.retrieval.core.api.model.smell.SmellFinding f : result.findings()) {
            views.add(new FixContextPacket.SmellFindingView(f.smellId(), f.smellKind(),
                    f.confidence() == null ? null : f.confidence().name(), f.evidence()));
        }
        return new FixContextPacket.SmellFindingsBlock(views, result.omittedCount() > 0, result.omittedCount());
    }

    private static FixContextPacket withSmellFindings(FixContextPacket p,
                                                      FixContextPacket.SmellFindingsBlock block) {
        return new FixContextPacket(p.status(), p.subject(), p.callers(), p.callees(), p.coverage(),
                p.coverageGap(), p.likelyChangeFiles(), p.doNotTouchFiles(), p.uncertainty(), p.risk(),
                p.recoveryHint(), p.crossModule(), p.packingEvidence(), p.negativeConstraints(),
                p.uncertaintyBlock(), p.testView(), p.omitted(), p.nextSteps(), p.tierMembership(),
                p.budgetExceededByMandatory(), p.effectiveTokenBudget(), p.serializedByteSize(), block);
    }

    // ===== feature 153 risk block (pure projection + 1-2 bounded reads; FR-001/004/005) =====

    /** The CLOSED config-diagnostic codes that surface on the risk block (153 changeRisk.* + 181 riskRules.*). */
    private static final java.util.Set<String> RISK_CONFIG_CODES = java.util.Set.of(
            io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskCodes.MALFORMED_SETTINGS,
            io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskCodes.UNKNOWN_KEY,
            io.effective.retrieval.core.runtime.fixcontext.risk.RiskRuleCodes.INVALID_RULE,
            io.effective.retrieval.core.runtime.fixcontext.risk.RiskRuleCodes.UNKNOWN_EDGE_TYPE,
            io.effective.retrieval.core.runtime.fixcontext.risk.RiskRuleCodes.UNKNOWN_FACT);

    /**
     * Feature 181 — derive the CLOSED {@link RiskFacts} via {@link RiskFactProvider} (the engine-internal
     * graph reads + uncertainty set-union/relational derivation moved out of here) and evaluate via
     * {@link RiskRuleEngine}. The 153 default rules reproduce the prior scorer output byte-exactly.
     */
    private RiskBlock riskBlock(GraphSnapshot snapshot, String subjectId, Artifact subjectArtifact,
                                String containingTypeId, List<Neighbor> callerNeighbors,
                                List<Neighbor> calleeNeighbors, TestCoverageView coverage,
                                RiskRuleSet riskRuleSet, List<String> configWarnings) {
        // Feature 189: subjectArtifact is the SAME in-scope object crossModule reads (structural FR-012
        // non-divergence for the crossed_boundary_count fact).
        RiskFacts facts = riskFactProvider.derive(snapshot, subjectId, subjectArtifact, containingTypeId,
                callerNeighbors, calleeNeighbors, coverage, riskRuleSet.referencedEdgeTypes());
        RiskBlock evaluated = riskRuleEngine.evaluate(facts, riskRuleSet);
        // Re-attach the loader's CLOSED risk-config diagnostics (the engine emits an empty configWarnings list).
        List<String> riskWarnings = configWarnings == null ? List.of()
                : configWarnings.stream().filter(RISK_CONFIG_CODES::contains).toList();
        if (riskWarnings.isEmpty()) {
            return evaluated;
        }
        return new RiskBlock(evaluated.overall(), evaluated.dominantAxis(), evaluated.subScores(),
                evaluated.weights(), evaluated.basis(), riskWarnings);
    }

    // ===== feature 155 crossModule projection (bounded; calls neighbors only; G6) =====

    private static final String MODULE_ROOT = "root";

    /**
     * The standalone label-derived cross-module signal (FR-015/016, G6). Over the {@code calls} caller+callee
     * neighbors, each neighbor's module is re-read via a bounded {@code snapshot.artifact(id)} (absent/blank →
     * {@code "root"}). A neighbor in a DIFFERENT module than the subject is a cross-module neighbor. A
     * root/DEFAULTED subject reports {@code "root"}/0/empty (no fabricated boundary, AC-002).
     */
    private static FixContextPacket.CrossModule crossModule(GraphSnapshot snapshot, Artifact subjectArtifact,
            List<Neighbor> callers, List<Neighbor> callees) {
        String subjectModule = subjectArtifact.module(); // Artifact constructor coerces blank → "root"
        if (subjectModule == null || subjectModule.isBlank() || MODULE_ROOT.equals(subjectModule)) {
            return new FixContextPacket.CrossModule(MODULE_ROOT, 0, 0, List.of());
        }
        int callerCount = 0;
        int calleeCount = 0;
        java.util.TreeSet<String> distinct = new java.util.TreeSet<>();
        for (Neighbor caller : callers) {
            String module = neighborModule(snapshot, caller.targetId());
            if (!subjectModule.equals(module)) {
                callerCount++;
                distinct.add(module);
            }
        }
        for (Neighbor callee : callees) {
            String module = neighborModule(snapshot, callee.targetId());
            if (!subjectModule.equals(module)) {
                calleeCount++;
                distinct.add(module);
            }
        }
        return new FixContextPacket.CrossModule(subjectModule, callerCount, calleeCount,
                List.copyOf(distinct));
    }

    private static String neighborModule(GraphSnapshot snapshot, String neighborId) {
        return snapshot.artifact(neighborId)
                .map(Artifact::module)
                .filter(module -> module != null && !module.isBlank())
                .orElse(MODULE_ROOT);
    }

    // Feature 181 — the dataRisk/entrypoint graph reads (isPublicEntrypoint / isPersistedEntityMember /
    // hasMigrationRisk / declaringClassFqn) MOVED VERBATIM to RiskFactProvider (the single fact authority).

    // ===== subject =====

    private static Subject subject(Artifact artifact, String containingTypeId) {
        // FR-003 / I1: source location + confidence come from the deterministic FIRST Evidence element
        // (Artifact has no confidence() accessor). evidence() is non-empty by Artifact's invariant.
        Evidence first = artifact.evidence().get(0);
        return new Subject(artifact.id(), nullSafe(artifact.name()), nullSafe(artifact.qualifiedName()),
                artifact.kind(), containingTypeId, first.sourcePath(), first.lineStart(), first.lineEnd(),
                first.confidence().name());
    }

    // ===== callers / callees (bounded `calls` projection) =====

    /**
     * Build {@link Neighbor}s from the subject's incoming ({@code incoming==true}, callers via {@code linksTo})
     * or outgoing ({@code callees} via {@code linksFrom}) {@code calls} edges. Reads the TWO DISTINCT honesty
     * fields ({@code link.confidence()} band + {@code link.fields().get("resolutionStrategy")} String) plus
     * {@code candidateCount}. Bounded: per-node accessor only.
     */
    private static List<Neighbor> neighbors(GraphSnapshot snapshot, Iterable<Link> links, boolean incoming,
                                            Map<String, Integer> multiplicityOut) {
        List<Neighbor> out = new ArrayList<>();
        for (Link link : links) {
            if (!LINK_CALLS.equals(link.type())) {
                continue;
            }
            String otherId = incoming ? link.sourceId() : link.targetId();
            Optional<Artifact> other = snapshot.artifact(otherId);
            String otherKind = other.map(Artifact::kind).orElse("");
            String otherName = other.map(a -> nullSafe(a.name())).orElse("");
            String strategy = stringField(link, FIELD_RESOLUTION_STRATEGY, FixContextPacket.STRATEGY_UNKNOWN);
            Integer candidateCount = intField(link, FIELD_CANDIDATE_COUNT);
            boolean iface = declaringTypeIsInterface(snapshot, otherId);
            String confidence = link.confidence().name();
            // Feature 343 (FR-014): project the two calls-facet keys onto the same Neighbor that already
            // carries candidateCount. Null when absent — the honest unlabelled reading, never defaulted to
            // "direct"/"must". DISPLAY only: this method keeps iterating EVERY LINK_CALLS edge with no
            // keep/drop applied, because assemble_fix_context is not one of the two flagship `calls` walks
            // (FR-005/FR-006 name impact and graph expansion, and only those).
            String invocationForm = stringField(link, FIELD_INVOCATION_FORM, null);
            String targetResolution = stringField(link, FIELD_TARGET_RESOLUTION, null);
            out.add(new Neighbor(otherId, otherKind, otherName, confidence, strategy, candidateCount, iface,
                    invocationForm, targetResolution));
            // multiplicity = the merged link's call-site count (FR-003). >=1 (Link evidence is never empty).
            int mult = Math.max(1, link.evidence().size());
            multiplicityOut.merge(otherId + " " + confidence, mult, Integer::sum);
        }
        return out;
    }

    // ===== files (Evidence.sourcePath projection) =====

    /** likelyChangeFiles = subject source + callee sources (distinct, sorted asc). */
    private static List<String> likelyChangeFiles(GraphSnapshot snapshot, Artifact subject,
                                                  List<Neighbor> callees) {
        TreeSet<String> paths = new TreeSet<>();
        addEvidencePath(subject, paths);
        for (Neighbor callee : callees) {
            snapshot.artifact(callee.targetId()).ifPresent(a -> addEvidencePath(a, paths));
        }
        return new ArrayList<>(paths);
    }

    /** doNotTouchFiles = containing-type source + caller sources (distinct, sorted asc). */
    private static List<String> doNotTouchFiles(GraphSnapshot snapshot, String containingTypeId,
                                                List<Neighbor> callers) {
        TreeSet<String> paths = new TreeSet<>();
        if (containingTypeId != null) {
            snapshot.artifact(containingTypeId).ifPresent(a -> addEvidencePath(a, paths));
        }
        for (Neighbor caller : callers) {
            snapshot.artifact(caller.targetId()).ifPresent(a -> addEvidencePath(a, paths));
        }
        return new ArrayList<>(paths);
    }

    private static void addEvidencePath(Artifact artifact, TreeSet<String> paths) {
        String path = artifact.evidence().get(0).sourcePath();
        if (path != null && !path.isBlank()) {
            paths.add(path);
        }
    }

    // ===== uncertainty: PROMOTED to the shared UncertaintyReadModel (C-1/FR-016); see the compose call in
    // assemble(...). The legacy per-Neighbor band counting + coverage interface-ambiguity fold (I-3) is gone. =====

    // ===== ordering + caps =====

    /** Confidence rank asc (EXACT==MANUAL < INFERRED < HEURISTIC), then target id asc (FR-013). */
    private static final Comparator<Neighbor> NEIGHBOR_ORDER =
            Comparator.<Neighbor>comparingInt(n -> confidenceRank(n.confidence()))
                    .thenComparing(Neighbor::targetId);

    private static int confidenceRank(String confidence) {
        return switch (confidence) {
            case "EXACT", "MANUAL" -> 0; // both certain bands (weight 1.0)
            case "INFERRED" -> 1;
            default -> 2; // HEURISTIC / anything else
        };
    }

    /**
     * Feature 156 (FR-002) — replace the old cap-slice with path-aggregated packet prioritization. GROUP the
     * sorted neighbors by the COMPOUND key {@code (targetId, confidenceBand)} (G2.5-C1 tier-safety: a
     * mixed-band caller splits into one group per band so no lower-band edge rides a higher band's score),
     * SCORE each group {@code P = multiplicity * ((conf_bp * role_bp)/10000)}, SELECT strictly first-fit over
     * {@code (bandRank asc, P desc, existing key)}, then EMIT the kept edges in the EXISTING NEIGHBOR_ORDER —
     * so a non-truncating list is byte-identical to today (selection is a no-op). When the list truncates, a
     * {@link PackingEvidence} block is keyed under {@code section} in {@code evidenceOut}.
     */
    private NeighborList selectNeighbors(GraphSnapshot snapshot, List<Neighbor> neighbors, String section,
            int cap, PackingWeights packingWeights, List<String> packingWarnings,
            Map<String, Integer> multiplicity, Map<String, PackingEvidence> evidenceOut) {
        List<Neighbor> sorted = new ArrayList<>(neighbors);
        sorted.sort(NEIGHBOR_ORDER);
        int total = sorted.size();
        if (total <= cap) {
            // No truncation → exact pre-156 behavior; no packingEvidence (H-4).
            return new NeighborList(List.copyOf(sorted), false, 0, null);
        }

        // GROUP by (targetId, confidenceBand), preserving each group's edges in the existing sorted order.
        LinkedHashMap<String, List<Neighbor>> groups = new LinkedHashMap<>();
        Map<String, Integer> firstOrdinal = new java.util.HashMap<>();
        for (int i = 0; i < sorted.size(); i++) {
            Neighbor n = sorted.get(i);
            String key = n.targetId() + " " + n.confidence();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(n);
            firstOrdinal.putIfAbsent(key, i);
        }

        boolean confidenceVaries = sorted.stream().map(Neighbor::confidence).distinct().count() > 1;
        boolean[] roleContributed = {false};
        List<PackingPriority.Group<Neighbor>> scored = new ArrayList<>();
        for (Map.Entry<String, List<Neighbor>> entry : groups.entrySet()) {
            List<Neighbor> edges = entry.getValue();
            Neighbor head = edges.get(0);
            int bandRank = confidenceRank(head.confidence());
            int roleBp = roleBp(snapshot, head.targetId(), packingWeights, roleContributed);
            int mult = multiplicity.getOrDefault(entry.getKey(), edges.size());
            long p = PackingPriority.score(mult, head.confidence(), roleBp, packingWeights);
            scored.add(new PackingPriority.Group<>(bandRank, p, firstOrdinal.get(entry.getKey()), edges));
        }

        PackingPriority.Selection<Neighbor> selection = PackingPriority.selectFirstFit(scored, cap);
        List<Neighbor> kept = new ArrayList<>(selection.kept());
        kept.sort(NEIGHBOR_ORDER); // EMIT in the existing order (not P order) — FR-002 step 5.

        int omitted = total - kept.size();
        boolean truncated = omitted > 0;
        String followup = truncated && !kept.isEmpty()
                ? section + "@after=" + kept.get(kept.size() - 1).targetId() : null;

        if (truncated) {
            evidenceOut.put(section, buildEvidence(scored, kept, selection, packingWeights, packingWarnings,
                    confidenceVaries, roleContributed[0], omitted, 0));
        }
        return new NeighborList(List.copyOf(kept), truncated, omitted, followup);
    }

    /** The active-basis {@link PackingEvidence} for a truncated neighbor section (FR-009). */
    private static PackingEvidence buildEvidence(List<PackingPriority.Group<Neighbor>> scored,
            List<Neighbor> kept, PackingPriority.Selection<Neighbor> selection, PackingWeights weights,
            List<String> packingWarnings, boolean confidenceVaries, boolean roleContributed, int omitted,
            int byteTrimmed) {
        java.util.Set<String> keptIds = new java.util.HashSet<>();
        for (Neighbor n : kept) {
            keptIds.add(n.targetId() + " " + n.confidence());
        }
        String basis = PackingPriority.scoreBasis(confidenceVaries, roleContributed);
        PackingEvidence.Builder b = PackingEvidence.builder(basis)
                .truncated(true)
                .kept(kept.size())
                .dropped(omitted)
                .byteTrimmed(byteTrimmed)
                .weights(weights.asMap())
                .configWarnings(packingWarnings);
        Long minKept = null;
        Long maxDropped = null;
        for (PackingPriority.Group<Neighbor> g : scored) {
            String key = g.edges().get(0).targetId() + " " + g.edges().get(0).confidence();
            int scoreInt = (int) Math.min(g.p(), Integer.MAX_VALUE);
            if (keptIds.contains(key)) {
                minKept = (minKept == null) ? g.p() : Math.min(minKept, g.p());
            } else {
                maxDropped = (maxDropped == null) ? g.p() : Math.max(maxDropped, g.p());
                b.addDropped(g.edges().get(0).targetId(), scoreInt);
            }
        }
        if (minKept != null) {
            b.minKeptScore((int) Math.min(minKept, Integer.MAX_VALUE));
        }
        if (maxDropped != null) {
            b.maxDroppedScore((int) Math.min(maxDropped, Integer.MAX_VALUE));
        }
        return b.build();
    }

    /**
     * Feature 156 (FR-011) — the BOUNDED declaring-class role fallback: read the neighbor's own
     * {@code architecturalRole} field; else a single declaring-type lookup's role; else the neutral weight
     * (never penalize honesty). O(1) per neighbor — NO transitive traversal, NO full scan.
     */
    private int roleBp(GraphSnapshot snapshot, String neighborId, PackingWeights weights,
                       boolean[] roleContributed) {
        String role = roleOf(snapshot, neighborId);
        if (role == null || role.isBlank() || ROLE_UNKNOWN.equals(role)) {
            String declaringId = declaringTypeId(snapshot, neighborId);
            if (declaringId != null) {
                role = roleOf(snapshot, declaringId);
            }
        }
        if (role == null || role.isBlank() || ROLE_UNKNOWN.equals(role)) {
            return PackingWeights.DEFAULT_ROLE_BP; // neutral — honest inertness (C-1)
        }
        int bp = weights.roleBp(role);
        if (bp != PackingWeights.DEFAULT_ROLE_BP) {
            roleContributed[0] = true;
        }
        return bp;
    }

    private static String roleOf(GraphSnapshot snapshot, String id) {
        return snapshot.artifact(id)
                .map(a -> a.fields().get(FIELD_ARCHITECTURAL_ROLE))
                .map(String::valueOf)
                .orElse(null);
    }

    private static FileList fileList(List<String> paths, String section, int cap) {
        // paths already distinct + sorted asc (TreeSet).
        int total = paths.size();
        boolean truncated = total > cap;
        List<String> capped = truncated ? List.copyOf(paths.subList(0, cap)) : List.copyOf(paths);
        int omitted = truncated ? total - cap : 0;
        String followup = truncated && !capped.isEmpty()
                ? section + "@after=" + capped.get(capped.size() - 1)
                : null;
        return new FileList(capped, truncated, omitted, followup);
    }

    // ===== serialized-size ceiling (deterministic trim; mirrors ArchitectureReadModel) =====

    /**
     * Defense-in-depth on top of the COUNT caps: a pathological corpus with very long ids/paths could push
     * the serialized payload over {@link #RESPONSE_SIZE_CEILING}. Trim the variable-size lists deterministically
     * (callees, then callers, then likelyChangeFiles, then doNotTouchFiles — dropping the lowest-ranked entry
     * each time and re-marking truncated/omittedCount/followupHandle) until it fits. The scalar headline
     * counts (uncertainty) + the subject + the embedded coverage are retained.
     */
    private FixContextPacket enforceResponseSize(FixContextPacket packet, GraphSnapshot snapshot,
            PackingWeights packingWeights, List<String> packingWarnings) {
        FixContextPacket candidate = packet;
        int calleeByteTrims = 0;
        int callerByteTrims = 0;
        while (serializedSize(candidate) > RESPONSE_SIZE_CEILING) {
            if (!candidate.callees().neighbors().isEmpty()) {
                candidate = withCallees(candidate, trimNeighbors(candidate.callees(), "callees"));
                candidate = withByteTrimEvidence(candidate, snapshot, "callees", candidate.callees(),
                        ++calleeByteTrims, packingWeights, packingWarnings);
            } else if (!candidate.callers().neighbors().isEmpty()) {
                candidate = withCallers(candidate, trimNeighbors(candidate.callers(), "callers"));
                candidate = withByteTrimEvidence(candidate, snapshot, "callers", candidate.callers(),
                        ++callerByteTrims, packingWeights, packingWarnings);
            } else if (!candidate.likelyChangeFiles().paths().isEmpty()) {
                candidate = withLikely(candidate, trimFiles(candidate.likelyChangeFiles(), "likelyChangeFiles"));
            } else if (!candidate.doNotTouchFiles().paths().isEmpty()) {
                candidate = withDoNotTouch(candidate, trimFiles(candidate.doNotTouchFiles(), "doNotTouchFiles"));
            } else {
                break; // nothing left to trim.
            }
        }
        return candidate;
    }

    /**
     * Feature 156 (FR-008/G2.5-M3) — the byte-ceiling trim drops the LOWEST-P single edge: RECOMPUTE the group
     * P from the CURRENT KEPT SET (re-group by the compound key, re-score), remove the minimum-P edge — ties
     * by the existing key's LAST position. P is NEVER stored on {@code Neighbor}; recompute-from-kept is the
     * only feasible path. The whole-group invariant is RELAXED at the byte ceiling ONLY.
     */
    private static NeighborList trimNeighbors(NeighborList list, String section) {
        List<Neighbor> kept = new ArrayList<>(list.neighbors());
        Neighbor victim = lowestPriorityEdge(kept);
        kept.remove(victim);
        String followup = kept.isEmpty() ? null : section + "@after=" + kept.get(kept.size() - 1).targetId();
        return new NeighborList(List.copyOf(kept), true, list.omittedCount() + 1, followup);
    }

    /** Recompute group P from the current kept set; the victim is the LAST edge of the minimum-P group. */
    private static Neighbor lowestPriorityEdge(List<Neighbor> kept) {
        LinkedHashMap<String, List<Neighbor>> groups = new LinkedHashMap<>();
        for (Neighbor n : kept) {
            groups.computeIfAbsent(n.targetId() + " " + n.confidence(), k -> new ArrayList<>()).add(n);
        }
        long minP = Long.MAX_VALUE;
        Neighbor victim = null;
        for (List<Neighbor> edges : groups.values()) {
            Neighbor head = edges.get(0);
            // Recompute P with DEFAULT weights/neutral role: the byte-trim only needs a relative ordering and
            // P stores no role; the count-cap selection already applied the configured weights. Band-then-P
            // (band primary, FR-006) keeps a HEURISTIC edge the first to go.
            int bandRank = confidenceRank(head.confidence());
            long base = PackingPriority.score(edges.size(), head.confidence(), PackingWeights.DEFAULT_ROLE_BP,
                    PackingWeights.DEFAULT);
            // Encode band as the dominant term (lower band = higher priority = trimmed LAST): use a composite
            // where a higher bandRank (less confident) yields a LOWER effective priority.
            long effective = (long) (2 - bandRank) * 1_000_000_000L + base;
            // ties on effective priority → drop the edge at the existing key's LAST position within the group.
            Neighbor candidate = edges.get(edges.size() - 1);
            if (effective < minP || (effective == minP && victim != null
                    && NEIGHBOR_ORDER.compare(candidate, victim) > 0)) {
                minP = effective;
                victim = candidate;
            }
        }
        return victim == null ? kept.get(kept.size() - 1) : victim;
    }

    /** Re-key the section's packingEvidence after a byte trim: new kept/dropped + the byteTrimmed count. */
    private FixContextPacket withByteTrimEvidence(FixContextPacket p, GraphSnapshot snapshot, String section,
            NeighborList trimmed, int byteTrims, PackingWeights weights, List<String> packingWarnings) {
        Map<String, PackingEvidence> evidence = p.packingEvidence() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(p.packingEvidence());
        List<Neighbor> kept = trimmed.neighbors();
        boolean confidenceVaries = kept.stream().map(Neighbor::confidence).distinct().count() > 1;
        boolean[] roleContributed = {false};
        List<PackingPriority.Group<Neighbor>> scored = new ArrayList<>();
        LinkedHashMap<String, List<Neighbor>> groups = new LinkedHashMap<>();
        for (Neighbor n : kept) {
            groups.computeIfAbsent(n.targetId() + " " + n.confidence(), k -> new ArrayList<>()).add(n);
        }
        int ord = 0;
        for (List<Neighbor> edges : groups.values()) {
            Neighbor head = edges.get(0);
            int roleBp = roleBp(snapshot, head.targetId(), weights, roleContributed);
            long score = PackingPriority.score(edges.size(), head.confidence(), roleBp, weights);
            scored.add(new PackingPriority.Group<>(confidenceRank(head.confidence()), score, ord++, edges));
        }
        PackingPriority.Selection<Neighbor> noOp =
                new PackingPriority.Selection<>(kept, 0, false);
        PackingEvidence ev = buildEvidence(scored, kept, noOp, weights, packingWarnings, confidenceVaries,
                roleContributed[0], trimmed.omittedCount(), byteTrims);
        evidence.put(section, ev);
        return withPackingEvidence(p, evidence);
    }

    private static FileList trimFiles(FileList list, String section) {
        List<String> kept = new ArrayList<>(list.paths());
        kept.remove(kept.size() - 1);
        String followup = kept.isEmpty() ? null : section + "@after=" + kept.get(kept.size() - 1);
        return new FileList(List.copyOf(kept), true, list.omittedCount() + 1, followup);
    }

    // Feature 268: the OK-path copy-helpers preserve the additive smellFindings (the ChangePacket-superset
    // fields are null on the OK path, so withSmellFindings(<15-arg base>, p.smellFindings()) re-stamps it).
    private static FixContextPacket withCallers(FixContextPacket p, NeighborList callers) {
        return withSmellFindings(new FixContextPacket(p.status(), p.subject(), callers, p.callees(), p.coverage(),
                p.coverageGap(), p.likelyChangeFiles(), p.doNotTouchFiles(), p.uncertainty(), p.risk(),
                p.recoveryHint(), p.crossModule(), p.packingEvidence(), p.negativeConstraints(),
                p.uncertaintyBlock()), p.smellFindings());
    }

    private static FixContextPacket withCallees(FixContextPacket p, NeighborList callees) {
        return withSmellFindings(new FixContextPacket(p.status(), p.subject(), p.callers(), callees, p.coverage(),
                p.coverageGap(), p.likelyChangeFiles(), p.doNotTouchFiles(), p.uncertainty(), p.risk(),
                p.recoveryHint(), p.crossModule(), p.packingEvidence(), p.negativeConstraints(),
                p.uncertaintyBlock()), p.smellFindings());
    }

    private static FixContextPacket withLikely(FixContextPacket p, FileList likely) {
        return withSmellFindings(new FixContextPacket(p.status(), p.subject(), p.callers(), p.callees(),
                p.coverage(), p.coverageGap(), likely, p.doNotTouchFiles(), p.uncertainty(), p.risk(),
                p.recoveryHint(), p.crossModule(), p.packingEvidence(), p.negativeConstraints(),
                p.uncertaintyBlock()), p.smellFindings());
    }

    private static FixContextPacket withDoNotTouch(FixContextPacket p, FileList dnt) {
        return withSmellFindings(new FixContextPacket(p.status(), p.subject(), p.callers(), p.callees(),
                p.coverage(), p.coverageGap(), p.likelyChangeFiles(), dnt, p.uncertainty(), p.risk(),
                p.recoveryHint(), p.crossModule(), p.packingEvidence(), p.negativeConstraints(),
                p.uncertaintyBlock()), p.smellFindings());
    }

    private static FixContextPacket withPackingEvidence(FixContextPacket p, Map<String, PackingEvidence> ev) {
        return withSmellFindings(new FixContextPacket(p.status(), p.subject(), p.callers(), p.callees(),
                p.coverage(), p.coverageGap(), p.likelyChangeFiles(), p.doNotTouchFiles(), p.uncertainty(),
                p.risk(), p.recoveryHint(), p.crossModule(), ev, p.negativeConstraints(),
                p.uncertaintyBlock()), p.smellFindings());
    }

    /**
     * Feature 168 (D1) — the EXACT actual-wire byte sizer reused by {@code ChangePacketReadModel} for the
     * budget-bounded pack. Promoted from {@code private static} to package-private so the new packer can size
     * each section/element AND the final assembled packet against the same serializer that produces the wire
     * payload (an honest, non-approximate {@code <= budget} guarantee; NOT the 083 estimator).
     */
    static int serializedSize(FixContextPacket packet) {
        try {
            return JSON.writeValueAsBytes(packet).length;
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            return 0; // unserializable → treat as within budget (the tool layer surfaces the failure).
        }
    }

    // ===== declaring-type traversal (graph-only; FR-006 interfaceCoverage + FR-003 containingType; I3) =====

    /** Declaring type id of {@code memberId} via the {@code declares} edge ({@code type --declares--> member}). */
    private static String declaringTypeId(GraphSnapshot snapshot, String memberId) {
        for (Link link : snapshot.linksTo(memberId)) {
            if (LINK_DECLARES.equals(link.type())) {
                return link.sourceId();
            }
        }
        return null;
    }

    /**
     * Feature 266 (US1/FR-002, A-207) — enumerate the class's declared {@code java.method} members by REUSING
     * the feature-207 traversal SHAPE ({@code TestCoverageReadModel.coveredByForClass}): iterate the class's
     * outbound {@code declares} edges, keep targets whose kind is {@code java.method}, in the deterministic
     * graph ENTRY_ORDER (the order {@code linksFrom} yields, which the 207 read model also relies on; the
     * downstream re-derives every section order, so iteration order only governs the union population, not the
     * emitted ordering). This MUST list the same member ids the 207 traversal does (asserted by an
     * ordering-equivalence test); it does NOT edit or call the coverage logic.
     */
    private static List<String> memberMethods(GraphSnapshot snapshot, String classId) {
        List<String> members = new ArrayList<>();
        for (Link link : snapshot.linksFrom(classId)) {
            if (!LINK_DECLARES.equals(link.type())) {
                continue;
            }
            String memberId = link.targetId();
            if (snapshot.artifact(memberId).map(a -> KIND_JAVA_METHOD.equals(a.kind())).orElse(false)) {
                members.add(memberId);
            }
        }
        return members;
    }

    /**
     * Feature 266 (US1/FR-002a) — merge a member's neighbor records into the global list, de-duplicated by the
     * FULL neighbor record. A caller/callee reached via two members collapses to ONE record; within-member
     * multiple call-site edges (which already produce identical records on the method path) likewise collapse,
     * with their call-site multiplicity preserved in the (separately-summed) multiplicity map. Confidence is
     * part of the record identity, so a same-target lower-confidence edge stays a DISTINCT record (the method
     * path's band-split contract), and the higher-confidence instance is retained.
     */
    private static void dedupeInto(List<Neighbor> from, List<Neighbor> into, java.util.Set<String> seen) {
        for (Neighbor n : from) {
            String key = n.targetId() + "\0" + n.confidence() + "\0" + n.resolutionStrategy()
                    + "\0" + n.candidateCount() + "\0" + n.interfaceCoverage() + "\0"
                    + n.targetKind() + "\0" + n.targetName();
            if (seen.add(key)) {
                into.add(n);
            }
        }
    }


    private static boolean declaringTypeIsInterface(GraphSnapshot snapshot, String memberId) {
        String declaringId = declaringTypeId(snapshot, memberId);
        if (declaringId == null) {
            return false;
        }
        return snapshot.artifact(declaringId)
                .map(a -> KIND_JAVA_INTERFACE.equals(a.kind()))
                .orElse(false);
    }

    // ===== field readers (generic Map values; missing → unknown/null, never fabricated) =====

    private static String stringField(Link link, String key, String fallback) {
        Object value = link.fields().get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value).trim();
    }

    private static Integer intField(Link link, String key) {
        Object value = link.fields().get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    // ===== envelopes =====

    private static FixContextPacket notIndexed() {
        return envelope(FixContextPacket.STATUS_NOT_INDEXED, FixContextPacket.NOT_INDEXED_HINT);
    }

    /** Feature 235 (FR-003b): present index, unresolved subject id (incl. loaded-but-empty) — not not_indexed. */
    private static FixContextPacket subjectNotFound() {
        return envelope(FixContextPacket.STATUS_SUBJECT_NOT_FOUND, FixContextPacket.SUBJECT_NOT_FOUND_HINT);
    }

    private static FixContextPacket unsupportedKind() {
        return envelope(FixContextPacket.STATUS_UNSUPPORTED_KIND, FixContextPacket.UNSUPPORTED_KIND_HINT);
    }

    private static FixContextPacket envelope(String status, String recoveryHint) {
        return new FixContextPacket(status, null,
                new NeighborList(List.of(), false, 0, null),
                new NeighborList(List.of(), false, 0, null),
                null, false,
                new FileList(List.of(), false, 0, null),
                new FileList(List.of(), false, 0, null),
                new Uncertainty(0, 0, 0, 0), null, recoveryHint,
                FixContextPacket.CrossModule.EMPTY, null,
                // Feature 166 (O-1): the 14-arg canonical ctor — no negativeConstraints on a non-ok envelope.
                null);
    }
}
