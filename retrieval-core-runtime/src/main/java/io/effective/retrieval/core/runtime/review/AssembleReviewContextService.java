package io.effective.retrieval.core.runtime.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.CalleeRef;
import io.effective.retrieval.core.api.model.review.DeterministicZone;
import io.effective.retrieval.core.api.model.review.FollowUp;
import io.effective.retrieval.core.api.model.review.FragmentsSection;
import io.effective.retrieval.core.api.model.review.MemberRef;
import io.effective.retrieval.core.api.model.review.ResolvedTarget;
import io.effective.retrieval.core.api.model.review.Resolution;
import io.effective.retrieval.core.api.model.review.ReviewBounds;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewDiagnostic;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.api.model.review.ReviewMeta;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewRole;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetReview;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import io.effective.retrieval.core.runtime.source.SourceFragmentService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * Feature 212 (RC1a, T022): the shared facade behind BOTH the {@code assemble_review_context} MCP tool and
 * the {@code review-context} CLI command (constitution V — one service, two surfaces). Resolves the active
 * snapshot per call via the SAME store the read tools use, resolves targets honestly via
 * {@link TargetResolver}, dispatches by role, and assembles the bounded two-zone {@link ReviewPacket}.
 *
 * <p>Stateless. Never throws: an unbound/unindexed project yields an honest {@code NOT_INDEXED} envelope
 * with empty deterministic targets and a {@code freshness.not_indexed} diagnostic (FR-015); an unsupported
 * role yields a {@code role.not_available} diagnostic (FR-006); empty targets yield {@code targets.empty}
 * (FR-013 unhappy path); {@code execution.mode=advisory} degrades to packet-only with
 * {@code execution.degraded_packet_only} (FR-016).
 */
public final class AssembleReviewContextService {

    /** Minimum soft response byte bound (the MCP schema caps the upper bound; transport owns the ceiling). */
    static final int MIN_RESPONSE_FLOOR = 1024;

    /**
     * Feature 232: the SAME plain mapper the executor uses to serialize the deterministic zone into the prompt
     * ({@code new ObjectMapper()} in {@code OpenAiCompatibleReviewExecutor}), so the service estimates the
     * fixed-prompt tokens over the ACTUAL bytes the executor will emit (R4/INV-10).
     */
    private static final ObjectMapper PROMPT_JSON = new ObjectMapper();

    /**
     * Feature 218: the dedicated byte budget for auto-retrieved advisory source fragments (total UTF-8
     * bytes of fragment {@code text}), independent of {@code maxContextItems}. Sized to fit comfortably
     * within the local model's context alongside the deterministic packet; configurability is a follow-up.
     */
    static final int FRAGMENTS_BYTE_BUDGET = 24_000;

    /**
     * Feature 224 (D3): the cap on the number of member anchors re-derived from the graph for a single
     * truncated target. Bounds worst-case body I/O on very large classes (a ~180-member class must not
     * trigger 180 body resolutions when the byte budget admits far fewer); 60 ≫ the ~30 bodies that fit in
     * {@link #FRAGMENTS_BYTE_BUDGET}, so the cap never starves the byte budget but bounds I/O. The first N by
     * the artifactId sort are kept (deterministic prefix).
     */
    static final int FRAGMENT_ANCHOR_MEMBER_CAP = 60;

    private final TargetResolver resolver;
    private final ReviewContextAssembler assembler;
    private final LegacyClaimCheckAdapter claimChecker = new LegacyClaimCheckAdapter();
    private final CitedIdVerifier citedIdVerifier = new CitedIdVerifier();
    private final io.effective.retrieval.core.api.model.review.ReviewExecutor executor;
    private final io.effective.retrieval.core.api.model.review.ReviewExecutorConfig executorConfig;

    /**
     * Feature 220: the richer (Lucene-backed) artifact lookup {@code get_code_fragment} already uses
     * ({@code RetrievalService.getArtifact} → {@code artifactSearch.getById}). Nullable: on the snapshot-only /
     * test path it is {@code null} and the advisory body-resolver falls back to {@code snapshot::artifact}.
     * When non-null, the advisory call site composes it Lucene-first with the snapshot as a fallback so the
     * resolved {@code FragmentResult} carries the same non-empty, project-root-relative {@code path}
     * {@code get_code_fragment} returns.
     */
    private final Function<String, Optional<io.effective.retrieval.core.api.model.Artifact>> artifactLookup;

    public AssembleReviewContextService(TargetResolver resolver, ReviewContextAssembler assembler) {
        this(resolver, assembler, NoopReviewExecutor.INSTANCE,
                io.effective.retrieval.core.api.model.review.ReviewExecutorConfig.disabled());
    }

    /** Feature 216 (RC3): inject a discovered executor + its config (default Noop + disabled). */
    public AssembleReviewContextService(TargetResolver resolver, ReviewContextAssembler assembler,
                                        io.effective.retrieval.core.api.model.review.ReviewExecutor executor,
                                        io.effective.retrieval.core.api.model.review.ReviewExecutorConfig config) {
        this(resolver, assembler, executor, config, null);
    }

    /**
     * Feature 220: inject the nullable Lucene-backed {@code artifactLookup} ({@code RetrievalService::getArtifact})
     * so the advisory body-resolver resolves bodies through the SAME lookup {@code get_code_fragment} uses,
     * yielding a non-empty resolvable {@code path}. A {@code null} lookup keeps the pre-220 snapshot-only
     * behavior (the snapshot/test path does not require a Lucene index).
     */
    public AssembleReviewContextService(TargetResolver resolver, ReviewContextAssembler assembler,
                                        io.effective.retrieval.core.api.model.review.ReviewExecutor executor,
                                        io.effective.retrieval.core.api.model.review.ReviewExecutorConfig config,
                                        Function<String, Optional<io.effective.retrieval.core.api.model.Artifact>>
                                                artifactLookup) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.assembler = Objects.requireNonNull(assembler, "assembler");
        this.executor = executor == null ? NoopReviewExecutor.INSTANCE : executor;
        this.executorConfig = config == null
                ? io.effective.retrieval.core.api.model.review.ReviewExecutorConfig.disabled() : config;
        this.artifactLookup = artifactLookup;
    }

    /**
     * Assemble the review packet for {@code roleToken}/{@code targets} against the index at
     * {@code projectRoot}. {@code controls}/{@code execution}/{@code cursor} are caller-tunable;
     * {@code fragments} are carried (RC1 echoes them, no reasoning). Never throws.
     */
    public ReviewPacket assemble(Path projectRoot, String roleToken, List<ReviewTarget> targets,
                                 List<ReviewFragment> fragments, ReviewControls controls,
                                 ReviewExecution execution, String cursor, GraphSnapshotStore graphStore) {
        return assemble(projectRoot, roleToken, targets, fragments, controls, execution, cursor, graphStore,
                List.of());
    }

    /** Feature 215: overload carrying structured architecture {@code claims}. */
    public ReviewPacket assemble(Path projectRoot, String roleToken, List<ReviewTarget> targets,
                                 List<ReviewFragment> fragments, ReviewControls controls,
                                 ReviewExecution execution, String cursor, GraphSnapshotStore graphStore,
                                 List<io.effective.retrieval.core.api.model.review.ClaimInput> claims) {
        GraphSnapshot snapshot = resolveSnapshot(projectRoot, graphStore);
        return assembleCore(snapshot, projectRoot, roleToken, targets, fragments, controls, execution, cursor,
                claims);
    }

    // ===== envelope builders =====

    private ReviewPacket envelope(String roleToken, GenerationFreshnessState freshness, GenerationInfo gen,
                                  List<ResolvedTarget> resolved, List<ResolvedTarget> unresolved,
                                  ReviewControls controls, List<ReviewDiagnostic> diagnostics,
                                  List<TargetReview> reviews, List<FollowUp> followUp) {
        return envelope(roleToken, freshness, gen, resolved, unresolved, controls, diagnostics, reviews,
                followUp, false, null, Confidence.HEURISTIC, List.of(), null, null, null);
    }

    private ReviewPacket envelope(String roleToken, GenerationFreshnessState freshness, GenerationInfo gen,
                                  List<ResolvedTarget> resolved, List<ResolvedTarget> unresolved,
                                  ReviewControls controls, List<ReviewDiagnostic> diagnostics,
                                  List<TargetReview> reviews, List<FollowUp> followUp,
                                  boolean truncated, String cursor, Confidence responseConfidence,
                                  List<io.effective.retrieval.core.api.model.review.ClaimCheck> claimChecks,
                                  FragmentsSection fragments,
                                  io.effective.retrieval.core.api.model.review.AdvisoryZone advisory) {
        return envelope(roleToken, freshness, gen, resolved, unresolved, controls, diagnostics, reviews,
                followUp, truncated, cursor, responseConfidence, claimChecks, fragments, advisory, null);
    }

    private ReviewPacket envelope(String roleToken, GenerationFreshnessState freshness, GenerationInfo gen,
                                  List<ResolvedTarget> resolved, List<ResolvedTarget> unresolved,
                                  ReviewControls controls, List<ReviewDiagnostic> diagnostics,
                                  List<TargetReview> reviews, List<FollowUp> followUp,
                                  boolean truncated, String cursor, Confidence responseConfidence,
                                  List<io.effective.retrieval.core.api.model.review.ClaimCheck> claimChecks,
                                  FragmentsSection fragments,
                                  io.effective.retrieval.core.api.model.review.AdvisoryZone advisory,
                                  io.effective.retrieval.core.api.model.review.FragmentManifest fragmentManifest) {
        ReviewBounds bounds = new ReviewBounds(controls.maxContextItems(), controls.perSectionCap(),
                controls.maxResponseSize(), 0);
        ReviewMeta meta = new ReviewMeta(ReviewMeta.TOOL, roleToken == null ? "" : roleToken, gen, freshness,
                resolved, unresolved, bounds, truncated, cursor, responseConfidence, diagnostics);
        String producedBy = gen == null ? "" : "generation-" + gen.graphGenerationId();
        DeterministicZone zone = new DeterministicZone(DeterministicZone.PROVENANCE, producedBy, reviews,
                followUp, claimChecks);
        // Advisory + fragments/manifest (if any) are attached BEFORE byte-stamping so serializedByteSize counts
        // the full payload (I-1); the deterministic zone is reused verbatim (non-mutation, I-3).
        return ReviewPacketWire.withStampedByteSize(
                new ReviewPacket(meta, zone, advisory, fragments, fragmentManifest));
    }

    private static List<FollowUp> followUps(List<ResolvedTarget> resolved) {
        if (resolved.isEmpty()) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        for (ResolvedTarget t : resolved) {
            ids.add(t.artifactId());
        }
        ids.sort(String::compareTo);
        List<FollowUp> out = new ArrayList<>();
        out.add(new FollowUp("impact", java.util.Map.of("artifactId", ids.get(0)),
                "Expand the reverse-impact radius beyond the packet bound."));
        out.add(new FollowUp("get_test_coverage", java.util.Map.of("artifactId", ids.get(0)),
                "Inspect the full member-union covering-test set."));
        out.add(new FollowUp("describe_artifact_structure", java.util.Map.of("artifactId", ids.get(0)),
                "Inspect the full structure beyond the packet bound."));
        out.add(new FollowUp("assemble_fix_context", java.util.Map.of("artifactId", ids.get(0)),
                "Assemble the change-context packet for this target."));
        return out;
    }

    private static Confidence rollup(List<ResolvedTarget> resolved, List<ResolvedTarget> unresolved) {
        if (!unresolved.isEmpty() || resolved.isEmpty()) {
            return Confidence.INFERRED;
        }
        for (ResolvedTarget t : resolved) {
            if (t.resolution() != Resolution.EXACT) {
                return Confidence.INFERRED;
            }
        }
        return Confidence.EXACT;
    }

    private static ReviewControls clamp(ReviewControls c) {
        // Apply only the soft floor; the MCP schema caps the upper bound and the transport owns the hard
        // ceiling (the 192/transport-specific value must not live in core-runtime).
        int maxResponse = Math.max(c.maxResponseSize(), MIN_RESPONSE_FLOOR);
        if (maxResponse == c.maxResponseSize()) {
            return c;
        }
        return new ReviewControls(c.include(), c.neighborhoodHops(), c.minConfidence(),
                c.maxContextItems(), maxResponse, c.perSectionCap());
    }

    private static GenerationInfo generation(GraphSnapshot snapshot) {
        return new GenerationInfo(snapshot.artifactGenerationId(), snapshot.graphGenerationId(),
                GenerationFreshnessState.CURRENT.name(), null, null);
    }

    private static GraphSnapshot resolveSnapshot(Path projectRoot, GraphSnapshotStore graphStore) {
        if (projectRoot == null || graphStore == null) {
            return null;
        }
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(projectRoot);
        if (!Files.exists(snapshotPath)) {
            return null;
        }
        try {
            return graphStore.load(snapshotPath);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Feature 212: an in-process overload for tests + embedded callers that already hold a snapshot (no
     * disk/store resolution). Same dispatch as the disk path; a null/empty snapshot yields NOT_INDEXED.
     */
    public ReviewPacket assembleFromSnapshot(GraphSnapshot snapshot, String roleToken,
                                             List<ReviewTarget> targets, List<ReviewFragment> fragments,
                                             ReviewControls controls, ReviewExecution execution, String cursor) {
        // No projectRoot on the snapshot-only path → fragment auto-retrieval is skipped (FR-001).
        return assembleCore(snapshot, null, roleToken, targets, fragments, controls, execution, cursor,
                List.of());
    }

    /** Feature 215: overload carrying structured architecture {@code claims} (architecture-reviewer). */
    public ReviewPacket assembleFromSnapshot(GraphSnapshot snapshot, String roleToken,
                                             List<ReviewTarget> targets, List<ReviewFragment> fragments,
                                             ReviewControls controls, ReviewExecution execution, String cursor,
                                             List<io.effective.retrieval.core.api.model.review.ClaimInput> claims) {
        return assembleCore(snapshot, null, roleToken, targets, fragments, controls, execution, cursor, claims);
    }

    private ReviewPacket assembleCore(GraphSnapshot snapshot, Path projectRoot, String roleToken,
                                      List<ReviewTarget> targets,
                                      List<ReviewFragment> fragments, ReviewControls controls,
                                      ReviewExecution execution, String cursor,
                                      List<io.effective.retrieval.core.api.model.review.ClaimInput> claims) {
        ReviewControls effectiveControls = clamp(controls == null ? ReviewControls.defaults() : controls);
        ReviewExecution effectiveExecution = execution == null ? ReviewExecution.defaults() : execution;
        List<ReviewTarget> effectiveTargets = targets == null ? List.of() : targets;
        List<ReviewDiagnostic> diagnostics = new ArrayList<>();
        // execution.mode=advisory is decided AFTER the packet is assembled (the executor runs over the
        // finished packet) — see the advisory block near the end of assembleCore.

        ReviewRole role = ReviewRole.fromToken(roleToken).orElse(null);

        if (snapshot == null || snapshot.artifactCount() == 0L) {
            diagnostics.add(ReviewDiagnostic.warning("freshness.not_indexed",
                    "No project is bound/indexed; run an index first. Returning an honest empty packet."));
            return envelope(roleToken, GenerationFreshnessState.NOT_INDEXED, null, List.of(), List.of(),
                    effectiveControls, diagnostics, List.of(), List.of());
        }

        GenerationInfo generation = generation(snapshot);

        if (effectiveTargets.isEmpty()) {
            diagnostics.add(ReviewDiagnostic.error("targets.empty",
                    "No targets supplied; provide at least one {ref, kind} target."));
            return envelope(roleToken, GenerationFreshnessState.CURRENT, generation, List.of(), List.of(),
                    effectiveControls, diagnostics, List.of(), List.of());
        }

        List<ResolvedTarget> all = resolver.resolveAll(snapshot, effectiveTargets);
        List<ResolvedTarget> resolved = new ArrayList<>();
        List<ResolvedTarget> unresolved = new ArrayList<>();
        for (ResolvedTarget t : all) {
            if (t.resolution().isResolved()) {
                resolved.add(t);
            } else {
                unresolved.add(t);
                if (t.resolution() == Resolution.AMBIGUOUS) {
                    diagnostics.add(ReviewDiagnostic.warning("target.ambiguous",
                            "Target '" + t.input().ref() + "' matched " + t.candidatesTotal()
                                    + " artifacts; not auto-picked (candidates listed)."));
                } else {
                    diagnostics.add(ReviewDiagnostic.warning("target.unresolved",
                            "Target '" + t.input().ref() + "' matched no artifact."));
                }
            }
        }

        // Implemented roles: code-reviewer (212), test-reviewer (213), architecture-reviewer (214, facts;
        // claimChecks lands in RC2b/215). Only an unknown/null role token short-circuits to role.not_available.
        if (role == null) {
            diagnostics.add(ReviewDiagnostic.warning("role.not_available",
                    "Role '" + roleToken + "' is not a recognized reviewer role "
                            + "(code-reviewer | test-reviewer | architecture-reviewer)."));
            return envelope(roleToken, GenerationFreshnessState.CURRENT, generation, resolved, unresolved,
                    effectiveControls, diagnostics, List.of(), List.of());
        }

        List<String> roleDefaults = switch (role) {
            case TEST_REVIEWER -> ReviewContextAssembler.TEST_REVIEWER_INCLUDES;
            case ARCHITECTURE_REVIEWER -> ReviewContextAssembler.ARCHITECTURE_REVIEWER_INCLUDES;
            default -> ReviewContextAssembler.CODE_REVIEWER_INCLUDES;
        };
        List<String> includes = effectiveControls.include().isEmpty()
                ? roleDefaults : effectiveControls.include();
        boolean uncoveredCallees = role == ReviewRole.TEST_REVIEWER;
        // Build the architecture facts index ONCE per call (one bounded snapshot pass) when needed
        // (architecture facts section, claimChecks no-cycle, and/or the feature-225 smell detector). Critique
        // C1: the index must ALSO be built for smells-including roles (code/test-reviewer), the roles N5
        // affects — otherwise the smell detector cannot run there.
        ArchitectureFactsIndex archIndex = (includes.contains("architecture") || includes.contains("claimChecks")
                || includes.contains("smells"))
                ? ArchitectureFactsIndex.of(snapshot) : null;
        ReviewContextAssembler.TruncationSink sink = new ReviewContextAssembler.TruncationSink();
        List<TargetReview> reviews = new ArrayList<>();
        for (ResolvedTarget t : resolved) {
            reviews.add(assembler.assemble(snapshot, t.artifactId(), includes, effectiveControls, sink,
                    uncoveredCallees, archIndex));
        }
        // FR-013: enforce maxContextItems as a TOTAL item budget across the deterministic zone (the
        // per-section caps above are the first bound; this trims the global total by the documented
        // keep-priority, flipping the sink whenever any item is dropped).
        reviews = assembler.enforceTotalBudget(reviews, effectiveControls.maxContextItems(), sink);
        // Feature 225 (AC8 / FR-003): emit smells.detector_unavailable ONLY when the detector genuinely
        // cannot run (the architecture facts index could not be built). When the detector ran (archIndex !=
        // null) the smells section is (findings, detectorAvailable=true) — even with zero findings — and the
        // diagnostic is NOT emitted (D3).
        if (includes.contains("smells") && archIndex == null) {
            diagnostics.add(ReviewDiagnostic.info("smells.detector_unavailable",
                    "No smell detector is present; the smells section is empty (empty-because-absent)."));
        }

        // claimChecks (feature 215): zone-level deterministic fact-checks, architecture-reviewer only.
        List<io.effective.retrieval.core.api.model.review.ClaimCheck> claimChecks = List.of();
        if (includes.contains("claimChecks") && archIndex != null) {
            List<io.effective.retrieval.core.api.model.review.ClaimInput> allClaims = new ArrayList<>();
            if (claims != null) {
                allClaims.addAll(claims);
            }
            allClaims.addAll(LegacyClaimCheckAdapter.parseFragments(fragments));
            List<io.effective.retrieval.core.api.model.review.ClaimCheck> evaluated = new ArrayList<>();
            for (io.effective.retrieval.core.api.model.review.ClaimInput claim : allClaims) {
                if (claim == null || claim.type() == null || claim.subject() == null) {
                    continue;
                }
                ResolvedTarget rt = resolver.resolve(snapshot, claim.subject());
                String subjectId = rt.resolution().isResolved() ? rt.artifactId() : null;
                evaluated.add(claimChecker.evaluate(snapshot, archIndex, claim.type(), subjectId,
                        claim.subject().ref(), claim.value()));
            }
            if (evaluated.size() > LegacyClaimCheckAdapter.CLAIM_CAP) {
                int omitted = evaluated.size() - LegacyClaimCheckAdapter.CLAIM_CAP;
                evaluated = new ArrayList<>(evaluated.subList(0, LegacyClaimCheckAdapter.CLAIM_CAP));
                sink.markTruncated();
                diagnostics.add(ReviewDiagnostic.warning("claimchecks.truncated",
                        omitted + " claim check(s) omitted beyond the cap of " + LegacyClaimCheckAdapter.CLAIM_CAP));
            }
            claimChecks = List.copyOf(evaluated);
        }

        List<FollowUp> followUp = followUps(resolved);
        boolean truncated = sink.truncated();
        String resultCursor = truncated ? "review:truncated" : null;
        Confidence responseConfidence = rollup(resolved, unresolved);

        // ===== RC3: optional, off-by-default advisory execution over the finished packet =====
        io.effective.retrieval.core.api.model.review.AdvisoryZone advisory = null;
        // Feature 218: the auto-retrieved source-fragments section. Non-null ONLY on the advisory path
        // (gate passed) so the packet-only path stays byte-identical; null otherwise.
        FragmentsSection fragmentsSection = null;
        // Feature 232: the slim manifest carried in the FINAL returned packet (fragments=null there); derived
        // from the SAME selected fragmentsSection so manifest and bodies cannot diverge.
        io.effective.retrieval.core.api.model.review.FragmentManifest fragmentManifest = null;
        if (ReviewExecution.MODE_ADVISORY.equals(effectiveExecution.mode())) {
            if (!executorConfig.enabled() || executor instanceof NoopReviewExecutor) {
                diagnostics.add(ReviewDiagnostic.warning("execution.degraded_packet_only",
                        "execution.mode=advisory requested but no enabled local-LLM executor is configured; "
                                + "degraded to packet-only."));
            } else {
                // Feature 218: auto-retrieve real source bodies for high-signal anchors (own members →
                // uncoveredCallees → smell-flagged), bounded by FRAGMENTS_BYTE_BUDGET. The resolver is the
                // core SourceFragmentService bound to the active projectRoot; with no projectRoot (the
                // snapshot-only path) it resolves nothing (auto-retrieval skipped, FR-001). The SAME list is
                // surfaced in the packet and fed to the executor (FR-010).
                // Feature 220: select the artifact lookup at the CALL SITE (bodyResolver's signature is
                // unchanged). When the Lucene-backed lookup is injected, compose it Lucene-first → snapshot
                // fallback so resolved bodies carry the same non-empty path get_code_fragment returns, without
                // regressing anchors the snapshot resolves but Lucene misses. Otherwise (snapshot-only/test
                // path) keep snapshot::artifact exactly as before.
                Function<String, Optional<io.effective.retrieval.core.api.model.Artifact>> effectiveLookup =
                        artifactLookup == null
                                ? snapshot::artifact
                                : id -> artifactLookup.apply(id).or(() -> snapshot.artifact(id));

                // Feature 232: derive the fragment TOKEN budget from the configured context window BEFORE
                // selection. estimateFixedPromptTokens covers everything the executor puts in the prompt
                // besides the fragment bodies: the ACTUAL serialized deterministic-zone JSON (estimated over
                // the SAME mapper the executor uses) + a generous scaffolding constant (R4/INV-10).
                String producedBy = generation == null ? "" : "generation-" + generation.graphGenerationId();
                DeterministicZone draftZone = new DeterministicZone(DeterministicZone.PROVENANCE, producedBy,
                        reviews, followUp, claimChecks);
                int fixedPromptTokens = PromptTokenEstimator.estimateFixedPromptTokens(serializeZone(draftZone));
                int tokenBudget = Math.max(0, executorConfig.contextTokens()
                        - io.effective.retrieval.core.api.model.review.ReviewExecutorConfig.RESERVED_OUTPUT_TOKENS
                        - fixedPromptTokens);
                if (tokenBudget <= 0) {
                    // The fixed prompt alone meets/exceeds the context window — select 0 fragments and emit a
                    // PRECISE diagnostic (numeric P > budget T), replacing the generic degrade FOR THIS CAUSE.
                    // The call still proceeds (the conservative estimate may still fit the real server); a real
                    // HTTP 400 remains caught by the existing degrade path. No silent loss — the manifest still
                    // records omittedCount + followupHandle (FR-010/INV-8).
                    int estimatedFixedAndOutput = fixedPromptTokens
                            + io.effective.retrieval.core.api.model.review.ReviewExecutorConfig.RESERVED_OUTPUT_TOKENS;
                    diagnostics.add(ReviewDiagnostic.warning("execution.packet_exceeds_context",
                            "estimated fixed-prompt tokens (" + estimatedFixedAndOutput + ", incl. "
                                    + io.effective.retrieval.core.api.model.review.ReviewExecutorConfig
                                            .RESERVED_OUTPUT_TOKENS
                                    + " reserved output) meet/exceed the configured contextTokens budget ("
                                    + executorConfig.contextTokens() + "); selected 0 source fragments."));
                }

                fragmentsSection = ReviewFragmentSelector.select(
                        anchorIds(reviews, id -> membersOf(snapshot, id)),
                        effectiveFragments(fragments), FRAGMENTS_BYTE_BUDGET, tokenBudget,
                        bodyResolver(projectRoot, effectiveLookup), diagnostics::add);

                // Feature 232 (FR-009): when the budget dropped fragments, surface the exact omittedCount.
                if (fragmentsSection.truncated()) {
                    diagnostics.add(ReviewDiagnostic.warning("fragments.context_truncated",
                            fragmentsSection.omittedCount() + " source fragment(s) omitted to fit the "
                                    + "byte/context-token budget; re-fetch via the manifest followupHandle."));
                }

                // The slim manifest is a pure 1:1 projection of the SAME selected set (FR-003).
                fragmentManifest = io.effective.retrieval.core.api.model.review.FragmentManifest.of(
                        fragmentsSection);

                // The executor runs over the FINISHED deterministic packet (built with the pre-advisory
                // diagnostics) WITH the full fragment bodies (FR-008); its deterministic zone is final, so
                // packetHash/byte-identity are stable (I-2).
                ReviewPacket draft = envelope(roleToken, GenerationFreshnessState.CURRENT, generation,
                        resolved, unresolved, effectiveControls, List.copyOf(diagnostics), reviews, followUp,
                        truncated, resultCursor, responseConfidence, claimChecks, fragmentsSection, null);
                // Feature 217 (F3) + Feature 221 (F4): resolve the effective dimensions by deterministic
                // precedence and forward via the withDimensions seam. Dimensions feed only the advisory
                // prompt, never the deterministic zone.
                //   1. per-call execution.dimensions (non-empty) wins (217).
                //   2. else profile executorConfig.dimensions() (non-empty) wins — forward executorConfig
                //      UNCHANGED (do NOT call withDimensions) to preserve the 217-tested behavior
                //      byte-for-byte; dimensions() is reliably empty (never null) when the profile omits it.
                //   3. else (Feature 238) the profile per-role override roleDimensions.<role> (non-empty) wins.
                //   4. else the F4 (feature 221) role-default for the resolved role (a concrete non-empty list;
                //      role is one of the 3 recognized roles here — an unknown role short-circuited above).
                io.effective.retrieval.core.api.model.review.ReviewExecutorConfig effectiveConfig;
                if (effectiveExecution.dimensions() != null && !effectiveExecution.dimensions().isEmpty()) {
                    effectiveConfig = executorConfig.withDimensions(effectiveExecution.dimensions());
                } else if (!executorConfig.dimensions().isEmpty()) {
                    effectiveConfig = executorConfig;
                } else if (!executorConfig.roleDimensionsFor(role.token()).isEmpty()) {
                    effectiveConfig = executorConfig.withDimensions(
                            executorConfig.roleDimensionsFor(role.token()));
                } else {
                    effectiveConfig = executorConfig.withDimensions(roleDefaultDimensions(role));
                }
                try {
                    io.effective.retrieval.core.api.model.review.AdvisoryZone raw =
                            executor.execute(draft, fragmentsSection.fragments(), effectiveConfig);
                    if (raw == null) {
                        diagnostics.add(ReviewDiagnostic.warning("execution.degraded_packet_only",
                                "the local-LLM executor produced no advisory; degraded to packet-only."));
                    } else {
                        advisory = citedIdVerifier.verify(raw, snapshot, PacketFactIndex.of(draft),
                                effectiveExecution.policy());
                        // Feature 240: the reject policy (now the default) drops ungrounded comments — surface
                        // the dropped count so the loss is visible (no silent loss). 0 dropped → no diagnostic.
                        io.effective.retrieval.core.api.model.review.VerifierReport vr =
                                advisory == null ? null : advisory.verifierReport();
                        if (vr != null && vr.rejected() > 0) {
                            diagnostics.add(ReviewDiagnostic.warning("execution.ungrounded_rejected",
                                    vr.rejected() + " ungrounded advisory comment(s) dropped by the reject "
                                            + "policy; set execution.policy=annotate-and-downgrade to keep and "
                                            + "flag them instead."));
                        }
                    }
                } catch (RuntimeException ex) {
                    diagnostics.add(ReviewDiagnostic.warning("execution.executor_unavailable",
                            "the local-LLM executor failed (" + ex.getClass().getSimpleName()
                                    + "); degraded to packet-only."));
                }
            }
        }

        // Feature 232: the FINAL returned packet carries the slim manifest, NOT the bodies (fragments=null),
        // so the response is bounded/auditable; the executor already received the full bodies above (FR-001).
        var packet = envelope(roleToken, GenerationFreshnessState.CURRENT, generation, resolved, unresolved,
                effectiveControls, diagnostics, reviews, followUp, truncated, resultCursor, responseConfidence,
                claimChecks, null, advisory, fragmentManifest);
        if (!ReviewExecution.MODE_PACKET_ONLY.equals(effectiveExecution.mode()) || !includes.contains("coverage"))
            return packet;
        return ReviewReferences.attach(packet, snapshot, projectRoot, effectiveTargets, effectiveControls);
    }

    /**
     * Feature 232: serialize the deterministic zone with the SAME mapper the executor uses, so the
     * fixed-prompt token estimate is over the ACTUAL prompt bytes. Never throws (a serialization failure
     * yields an empty string → the scaffolding constant alone bounds the budget).
     */
    private static String serializeZone(DeterministicZone zone) {
        try {
            return PROMPT_JSON.writeValueAsString(zone);
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            return "";
        }
    }

    /**
     * Feature 221 (F4): the ROLE-DEFAULT advisory dimensions for a resolved role — the deterministic
     * fallback applied (via {@link io.effective.retrieval.core.api.model.review.ReviewExecutorConfig#withDimensions})
     * when neither a per-call {@code execution.dimensions} nor a profile {@code review-llm.dimensions} is set.
     * Each set names the high-signal facts that role's deterministic packet already carries (so the advisory
     * model is steered to evidence it actually has, and the citedId-verifier drops anything fabricated):
     * code-reviewer → correctness/maintainability (grounded in 218 source bodies) + smells; test-reviewer →
     * coverage/testability/uncovered-callees (its coverage + uncoveredCallees includes); architecture-reviewer →
     * coupling/layering/cycles (its architecture facts include). A {@code null}/unrecognized role yields the
     * generic fallback {@code [correctness, maintainability]} — identical to the executor's hardcoded last
     * resort, so the two never diverge. On the live service path an unknown role short-circuits to
     * {@code role.not_available} before the advisory block (so {@code null} here is a directly-unit-testable
     * resolver guarantee, not a reachable live tier). The sets are tunable in a future profile/config key.
     */
    static List<String> roleDefaultDimensions(ReviewRole role) {
        if (role == null) {
            return List.of("correctness", "maintainability");
        }
        return switch (role) {
            case CODE_REVIEWER -> List.of("correctness", "maintainability", "smells");
            case TEST_REVIEWER -> List.of("coverage", "testability", "uncovered-callees");
            case ARCHITECTURE_REVIEWER -> List.of("coupling", "layering", "cycles");
        };
    }

    /**
     * Feature 218: the body-resolver bound to the active project. Reuses the core {@link SourceFragmentService}
     * (one instance, reused across anchors) with NO per-call byte cap ({@code maxResponseSize=0}) so bodies
     * are returned WHOLE (never byte-cut/partial) — only the selector's aggregate byte budget governs
     * inclusion. A resolve/read FAILURE (the reader returns a {@code FragmentResult} with {@code content==null}
     * on no-location / missing / unreadable / unsafe-path) is mapped to {@code Optional.empty()} so the
     * selector reports it as a diagnostic, NOT a budget omission (FR-007). With no projectRoot (the
     * snapshot-only path) auto-retrieval is skipped entirely (FR-001).
     */
    static Function<String, Optional<FragmentResult>> bodyResolver(
            Path projectRoot, Function<String, Optional<io.effective.retrieval.core.api.model.Artifact>> lookup) {
        if (projectRoot == null) {
            return id -> Optional.empty();
        }
        SourceFragmentService source = new SourceFragmentService();
        return id -> {
            FragmentResult body = source.getFragment(projectRoot, id, null, 0, 0, lookup);
            return body.content() == null ? Optional.empty() : Optional.of(body);
        };
    }

    /**
     * Feature 218: the ordered, category-major anchor artifact IDs for fragment auto-retrieval —
     * own members (every target's structure section) → uncoveredCallees → smell-flagged members. The
     * selector de-duplicates by artifactId (first occurrence wins); blank IDs are dropped there.
     *
     * <p>Feature 224 (FR-001/D1/D4): when a target's {@code structure()} is present and {@code truncated()},
     * the displayed members list is the budget-trimmed shown set (possibly empty) rather than the class's real
     * member set, so own-member anchors are RE-DERIVED from the graph via {@code memberResolver} (classId →
     * sorted member artifactIds) and capped at {@link #FRAGMENT_ANCHOR_MEMBER_CAP}. When NOT truncated the
     * shown {@code members()} ARE the full set, so they are used verbatim and the resolver is NOT consulted
     * (zero regression for the common small-class case). Passes 2 (uncoveredCallees) and 3 (smells) are
     * unchanged, as is the overall order (members → uncoveredCallees → smells).
     */
    static List<String> anchorIds(List<TargetReview> reviews,
                                  java.util.function.Function<String, List<String>> memberResolver) {
        List<String> ids = new ArrayList<>();
        for (TargetReview review : reviews) {
            if (review.structure() != null) {
                if (review.structure().truncated()) {
                    List<String> resolved = memberResolver.apply(review.structure().artifactId());
                    int cap = Math.min(resolved.size(), FRAGMENT_ANCHOR_MEMBER_CAP);
                    for (int i = 0; i < cap; i++) {
                        ids.add(resolved.get(i));
                    }
                } else {
                    for (MemberRef member : review.structure().members()) {
                        ids.add(member.artifactId());
                    }
                }
            }
        }
        for (TargetReview review : reviews) {
            if (review.coverage() != null) {
                for (CalleeRef callee : review.coverage().uncoveredCallees()) {
                    ids.add(callee.artifactId());
                }
            }
        }
        for (TargetReview review : reviews) {
            if (review.smells() != null) {
                for (Map<String, Object> finding : review.smells().findings()) {
                    Object id = finding.get("artifactId");
                    if (id instanceof String s && !s.isBlank()) {
                        ids.add(s);
                    }
                }
            }
        }
        return ids;
    }

    /**
     * Feature 224 (FR-003/D5): the snapshot-backed member-anchor resolver — enumerate {@code classId}'s
     * declared members via {@code snapshot.linksFrom(classId)} filtered to {@code "declares"}, resolve each
     * {@code link.targetId()} via {@code snapshot.artifact(...)}, DROP any target absent from the snapshot
     * (dangling-edge skip), key on the resolved artifact's own {@code id()}, and sort by that id. Mirrors
     * {@link ReviewContextAssembler}'s structure-section member loop EXACTLY (no kind filter), so it yields the
     * same id set/order the structure section would have produced before truncation.
     */
    static List<String> membersOf(GraphSnapshot snapshot, String classId) {
        List<String> ids = new ArrayList<>();
        for (io.effective.retrieval.core.api.model.Link link : snapshot.linksFrom(classId)) {
            if (!ReviewContextAssembler.DECLARES.equals(link.type())) {
                continue;
            }
            Optional<io.effective.retrieval.core.api.model.Artifact> member = snapshot.artifact(link.targetId());
            if (member.isEmpty()) {
                continue;
            }
            ids.add(member.get().id());
        }
        ids.sort(String::compareTo);
        return ids;
    }

    private static List<ReviewFragment> effectiveFragments(List<ReviewFragment> fragments) {
        return fragments == null ? List.of() : fragments;
    }
}
