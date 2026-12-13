package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import java.util.List;
import java.util.Map;

/**
 * Feature 086 — the BOUNDED, deterministic, evidence-backed change-context packet returned by the
 * {@code assemble_fix_context} MCP tool and the {@code fix-context} CLI command (both via the shared
 * {@link FixContextService}). v1 subject kind is {@code java.method} ONLY.
 *
 * <p>This is a pure READ model computed per call by {@link FixContextReadModel} from the active
 * {@code GraphSnapshot}. It mints NO new facts/links, re-runs NO resolver, calls NO LLM, and emits NO raw
 * source bodies: every section is a projection of already-persisted {@code calls}/{@code declares}/
 * {@code same_method_as}/{@code tests} edges + source {@code Evidence}. The coverage section DELEGATES to the
 * feature-118 {@link TestCoverageView} (no re-implementation).
 *
 * <p><b>Bounded by construction</b> (constitution VI): every enumerated list is capped (see
 * {@link FixContextReadModel} caps) and carries {@code truncated}/{@code omittedCount} + a stable,
 * SECTION-DISAMBIGUATED {@code followupHandle}; the {@link Uncertainty} section is four FULL (uncapped)
 * scalar counts.
 *
 * <p><b>Plugin-first</b>: every kind/link reference is a registered namespaced STRING; this type,
 * {@link FixContextReadModel}, and {@link FixContextService} import NO {@code io.effective.retrieval.plugin.*}
 * package (enforced by {@code FixContextReadModelImportGuardTest}).
 *
 * <p><b>Evidence-backed honesty</b> (constitution III): each neighbor surfaces BOTH its persisted
 * {@code confidence} band AND a SEPARATE {@code resolutionStrategy} string; a missing strategy → {@code
 * "unknown"} (never fabricated). A method with zero covering tests reports {@link #coverageGap()} {@code true}
 * with {@code coverage.status == "ok"} — a first-class honest answer, NOT a not-indexed error.
 */
public record FixContextPacket(
        String status,
        Subject subject,
        NeighborList callers,
        NeighborList callees,
        TestCoverageView coverage,
        boolean coverageGap,
        FileList likelyChangeFiles,
        FileList doNotTouchFiles,
        Uncertainty uncertainty,
        RiskBlock risk,
        String recoveryHint,
        CrossModule crossModule,
        Map<String, PackingEvidence> packingEvidence,
        NegativeConstraintsBlock negativeConstraints,
        io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock uncertaintyBlock,
        // ===== Feature 168 (the ChangePacket superset) — additive, normalized in the canonical ctor =====
        ChangePacketTestView testView,
        List<OmittedSection> omitted,
        List<NextStep> nextSteps,
        List<String> tierMembership,
        boolean budgetExceededByMandatory,
        Integer effectiveTokenBudget,
        Integer serializedByteSize,
        // ===== Feature 268 (FR-016..FR-018) — additive scope-filtered smell findings section =====
        SmellFindingsBlock smellFindings
) {

    /**
     * Feature 156 (FR-009/G2-H4) — the section-keyed packing-policy evidence. Present (non-null,
     * non-empty) ONLY when ≥1 neighbor section ({@code "callers"}/{@code "callees"}) truncated; absent
     * otherwise so a non-truncating packet is byte-identical to the pre-156 golden (H-4). NO defaulting
     * secondary constructor (155 precedent: a defaulting overload RESET {@code crossModule} and caused the
     * 155 crossModule-reset bug) — the CANONICAL constructor is the SOLE constructor.
     *
     * <p>Feature 167 — {@code uncertaintyBlock} is the SHARED full block; the legacy {@link Uncertainty}
     * section is DERIVED from it (single source of truth, C-1). Null on a non-ok envelope.
     */
    public FixContextPacket {
        // Normalize absent/empty to NULL (not an empty map) so a non-truncating packet serializes WITHOUT a
        // packingEvidence field — the H-4 byte-identity guarantee. Jackson omits a null field by default.
        packingEvidence = (packingEvidence == null || packingEvidence.isEmpty())
                ? null : Map.copyOf(packingEvidence);
        // Feature 168 — normalize the additive list fields to immutable empties (Jackson emits [] for these;
        // testView/effectiveTokenBudget/serializedByteSize stay null when absent so the un-evolved packet omits
        // them). budgetExceededByMandatory defaults to false via the forwarding ctors below.
        omitted = omitted == null ? List.of() : List.copyOf(omitted);
        nextSteps = nextSteps == null ? List.of() : List.copyOf(nextSteps);
        tierMembership = tierMembership == null ? List.of() : List.copyOf(tierMembership);
        // Feature 268 (FR-017/FR-018): normalize an empty findings section to NULL (not an empty block) so a
        // zero-findings packet serializes WITHOUT a smellFindings key — byte-identical to pre-feature output,
        // matching the empty-packingEvidence/risk/negative null-on-empty convention. Jackson omits a null field.
        smellFindings = (smellFindings == null || smellFindings.findings().isEmpty()) ? null : smellFindings;
    }

    /**
     * Feature 166 — back-compat 14-arg constructor (no {@code uncertaintyBlock}); the field defaults to null.
     * Used by non-ok envelopes and pre-167 test fixtures. Forwards the feature-168 ChangePacket fields as
     * absent/null/false (the {@code packingEvidence} null-normalization precedent; NO field-resetting overload).
     */
    public FixContextPacket(String status, Subject subject, NeighborList callers, NeighborList callees,
                            TestCoverageView coverage, boolean coverageGap, FileList likelyChangeFiles,
                            FileList doNotTouchFiles, Uncertainty uncertainty, RiskBlock risk,
                            String recoveryHint, CrossModule crossModule,
                            Map<String, PackingEvidence> packingEvidence,
                            NegativeConstraintsBlock negativeConstraints) {
        this(status, subject, callers, callees, coverage, coverageGap, likelyChangeFiles, doNotTouchFiles,
                uncertainty, risk, recoveryHint, crossModule, packingEvidence, negativeConstraints, null);
    }

    /**
     * Feature 167 — 15-arg constructor (adds {@code uncertaintyBlock}); the feature-168 ChangePacket fields
     * default to absent/null/false. This is the constructor the un-evolved {@link FixContextReadModel}.assemble
     * path uses, so a packet built without a token budget is byte-identical except for the ChangePacket-superset
     * fields the EVOLVE adds (the goldens are re-baselined for the test-view swap; see 168 plan).
     */
    public FixContextPacket(String status, Subject subject, NeighborList callers, NeighborList callees,
                            TestCoverageView coverage, boolean coverageGap, FileList likelyChangeFiles,
                            FileList doNotTouchFiles, Uncertainty uncertainty, RiskBlock risk,
                            String recoveryHint, CrossModule crossModule,
                            Map<String, PackingEvidence> packingEvidence,
                            NegativeConstraintsBlock negativeConstraints,
                            io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock uncertaintyBlock) {
        this(status, subject, callers, callees, coverage, coverageGap, likelyChangeFiles, doNotTouchFiles,
                uncertainty, risk, recoveryHint, crossModule, packingEvidence, negativeConstraints,
                uncertaintyBlock, null, null, null, null, false, null, null, null);
    }

    /**
     * Feature 268 — back-compat 22-arg constructor (the pre-268 ChangePacket-superset canonical shape, before
     * the additive {@code smellFindings}): the new section defaults to {@code null} (absent). Keeps every
     * pre-268 22-arg caller (ChangePacket wire/stamp helpers + their tests) compiling with the absent default.
     */
    public FixContextPacket(String status, Subject subject, NeighborList callers, NeighborList callees,
                            TestCoverageView coverage, boolean coverageGap, FileList likelyChangeFiles,
                            FileList doNotTouchFiles, Uncertainty uncertainty, RiskBlock risk,
                            String recoveryHint, CrossModule crossModule,
                            Map<String, PackingEvidence> packingEvidence,
                            NegativeConstraintsBlock negativeConstraints,
                            io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock uncertaintyBlock,
                            ChangePacketTestView testView, List<OmittedSection> omitted, List<NextStep> nextSteps,
                            List<String> tierMembership, boolean budgetExceededByMandatory,
                            Integer effectiveTokenBudget, Integer serializedByteSize) {
        this(status, subject, callers, callees, coverage, coverageGap, likelyChangeFiles, doNotTouchFiles,
                uncertainty, risk, recoveryHint, crossModule, packingEvidence, negativeConstraints,
                uncertaintyBlock, testView, omitted, nextSteps, tierMembership, budgetExceededByMandatory,
                effectiveTokenBudget, serializedByteSize, null);
    }

    /** Status when the project is bound + indexed and the {@code java.method} packet is materialized. */
    public static final String STATUS_OK = "ok";

    /** Status when the subject resolves but its kind is NOT {@code java.method} (v1 supports java.method only). */
    public static final String STATUS_UNSUPPORTED_KIND = "fix_context.unsupported_subject_kind";

    /** Status when nothing is bound/indexed (the on-disk snapshot is absent / {@code snapshot == null}). */
    public static final String STATUS_NOT_INDEXED = "fix_context.not_indexed";

    /**
     * Feature 235 (FR-003b): the project IS indexed (snapshot present) but no artifact matches the
     * requested subject id — including the loaded-but-empty index (191 I-A: an empty index is an honest
     * success, NOT not_indexed). Distinct from {@link #STATUS_NOT_INDEXED} (the true unbound case) so an
     * agent on a present index does NOT fall into the futile "run index first" loop trap.
     */
    public static final String STATUS_SUBJECT_NOT_FOUND = "fix_context.subject_not_found";

    /** Recovery hint pinned for the unsupported-kind rejection (AC-001; feature 266 widened to java.class). */
    public static final String UNSUPPORTED_KIND_HINT =
            "fix_context supports java.method and java.class; pass a java.method or java.class artifact id.";

    /** Recovery hint pinned for the not-indexed envelope. */
    public static final String NOT_INDEXED_HINT =
            "No project is bound/indexed; run `index` first.";

    /**
     * Feature 235 (FR-003b): the subject-not-found hint MUST NOT instruct an unconditional re-index — the
     * project is already indexed; the subject id simply does not resolve.
     */
    public static final String SUBJECT_NOT_FOUND_HINT =
            "The project is indexed, but no artifact matches this subject id; check the id or re-index "
            + "if the code changed.";

    /** {@code "unknown"} surfaced when a neighbor link omits the {@code resolutionStrategy} field (FR-006). */
    public static final String STRATEGY_UNKNOWN = "unknown";

    public boolean indexed() {
        return STATUS_OK.equals(status);
    }

    public boolean supported() {
        return STATUS_OK.equals(status);
    }

    /**
     * The resolved {@code java.method} subject. {@code sourcePath}/{@code lineStart}/{@code lineEnd}/
     * {@code confidence} are read from the DETERMINISTIC first {@code Evidence} element ({@code
     * artifact.evidence().get(0)}) — {@code Artifact} has NO {@code confidence()} accessor (FR-003).
     */
    public record Subject(
            String id,
            String name,
            String qualifiedName,
            String kind,
            String containingTypeId,
            String sourcePath,
            Integer lineStart,
            Integer lineEnd,
            String confidence
    ) {
    }

    /**
     * One caller/callee {@code calls} neighbor. {@code confidence} ∈ {EXACT, INFERRED, HEURISTIC} from
     * {@code link.confidence()}; {@code resolutionStrategy} ∈ {exact-member, single-implementor-interface,
     * declaring-class-fallback, unknown} from {@code link.fields().get("resolutionStrategy")} — two DISTINCT
     * fields (FR-006). {@code candidateCount} (feature 084) is null when absent.
     */
    public record Neighbor(
            String targetId,
            String targetKind,
            String targetName,
            String confidence,
            String resolutionStrategy,
            Integer candidateCount,
            boolean interfaceCoverage,
            // Feature 343 (FR-014): the two calls-facet keys, projected onto the same object that already
            // carries candidateCount. Null when the link is unlabelled (an index predating the mint).
            // DISPLAY only — this record is never filtered on them; the flagship `calls` walks are impact
            // and graph expansion, not assemble_fix_context's neighbor lists.
            String invocationForm,
            String targetResolution
    ) {
        /**
         * Feature 343: back-compat 7-arg constructor (the prior canonical signature ending in
         * {@code interfaceCoverage}) — both facet keys default to {@code null} (unlabelled) so every
         * existing positional call site compiles and behaves unchanged.
         */
        public Neighbor(String targetId, String targetKind, String targetName, String confidence,
                String resolutionStrategy, Integer candidateCount, boolean interfaceCoverage) {
            this(targetId, targetKind, targetName, confidence, resolutionStrategy, candidateCount,
                    interfaceCoverage, null, null);
        }
    }

    /**
     * A capped list of neighbors. {@code followupHandle} is SECTION-DISAMBIGUATED ({@code callers@after=<id>}
     * / {@code callees@after=<id>}) so a subject's two truncated neighbor lists never collide (FR-012/O2).
     */
    public record NeighborList(
            List<Neighbor> neighbors,
            boolean truncated,
            int omittedCount,
            String followupHandle
    ) {
    }

    /**
     * A capped list of distinct, ascending-sorted, project-root-relative file paths. {@code followupHandle}
     * is SECTION-DISAMBIGUATED ({@code likelyChangeFiles@after=<path>} / {@code doNotTouchFiles@after=<path>}).
     */
    public record FileList(
            List<String> paths,
            boolean truncated,
            int omittedCount,
            String followupHandle
    ) {
    }

    /**
     * Feature 167 (C-1/FR-016) — the PROMOTED uncertainty section: four strict scalars DERIVED from the shared
     * {@code UncertaintyBlock} (single source of truth; never recomputed in parallel). Strict bands:
     * {@code inferredLinkCount} is strict {@code Confidence.INFERRED} (no longer the legacy
     * {@code !EXACT && !MANUAL}, so HEURISTIC links are NOT also counted as inferred);
     * {@code heuristicLinkCount} is strict {@code Confidence.HEURISTIC}; {@code unpinnedCallCount} is the
     * merged declaring-class-fallback count (C3); {@code interfaceDispatchCount} is STRUCTURAL-only
     * {@code declaringTypeIsInterface} — the legacy {@code coverage.notes().interfaceAmbiguityCount()} fold is
     * REMOVED (I-3), so the value MAY differ from the old combined {@code interfaceAmbiguityCount} by design.
     */
    public record Uncertainty(
            int inferredLinkCount,
            int heuristicLinkCount,
            int unpinnedCallCount,
            int interfaceDispatchCount
    ) {
    }

    /**
     * Feature 268 (FR-016..FR-018) — the bounded, scope-filtered smell-findings section for the subject
     * (the SAME P1 artifact-scope roll-up {@code detect_smells} uses). A pure projection alongside the
     * risk/negative-constraints blocks: present-when-populated, ABSENT (the canonical ctor normalizes an
     * empty block to {@code null}) when empty or on a non-ok envelope — so a zero-findings packet is
     * byte-identical to pre-feature output. Bounded by {@code SMELL_FINDINGS_CAP} with honest truncation.
     */
    public record SmellFindingsBlock(
            List<SmellFindingView> findings,
            boolean truncated,
            int omittedCount
    ) {
        public SmellFindingsBlock {
            findings = findings == null ? List.of() : List.copyOf(findings);
        }
    }

    /**
     * Feature 268 — the thin projection of a {@code SmellFinding} the packet needs: stable {@code smellId},
     * {@code smellKind}, {@code confidence}, and evidence. NOT the full finding (metrics/explanation/followUp
     * stay on {@code detect_smells}); the fix-context section surfaces "what smell, how sure, where".
     */
    public record SmellFindingView(
            String smellId,
            String smellKind,
            String confidence,
            List<io.effective.retrieval.core.api.model.smell.SmellEvidence> evidence
    ) {
        public SmellFindingView {
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }
    }

    /**
     * Feature 155 (FR-015/016, O-2, G6) — the STANDALONE label-derived cross-module signal on the java.method
     * packet (NOT folded into the 153 {@link RiskBlock}). Computed over the {@code calls} caller+callee
     * neighbors only, each neighbor's {@code module} re-read via a bounded {@code snapshot.artifact(id)}
     * (the {@code Neighbor} record drops {@code module} — G6); an absent/blank neighbor module counts as
     * {@code "root"}. A root/DEFAULTED subject reports {@code "root"}/0/empty (no fabricated boundary). There
     * is NO {@code moduleDependencyKnown} key (G2 — {@code GraphSnapshot} has no bounded
     * {@code artifactsOfKind}).
     */
    public record CrossModule(
            String subjectModule,
            int crossModuleCallerCount,
            int crossModuleCalleeCount,
            List<String> modules
    ) {
        /** The root/empty projection for a not-indexed/root/DEFAULTED subject. */
        public static final CrossModule EMPTY = new CrossModule("root", 0, 0, List.of());

        public CrossModule {
            subjectModule = subjectModule == null || subjectModule.isBlank() ? "root" : subjectModule;
            modules = modules == null ? List.of() : List.copyOf(modules);
        }
    }
}
