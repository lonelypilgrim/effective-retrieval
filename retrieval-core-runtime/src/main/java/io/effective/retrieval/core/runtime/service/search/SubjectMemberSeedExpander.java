package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 309 — member-aware subject seeding.
 *
 * <p><b>Why this exists.</b> A caller calls a <em>member</em>, not a type. Measured on the pinned
 * OpenMRS corpus (44,151 {@code calls} edges): 37,542 target a member, and 6,609 target a type — all
 * {@code HEURISTIC}, all from one fallback (an unresolved {@code new Foo()} attributed to its class).
 * So feature 299's resolved <em>type</em> subject, walked one reverse hop, reaches <b>5</b> of the 638
 * reverse-{@code calls} edges around {@code PatientService}; the other <b>633</b> hang off its 54
 * declared members, one {@code declares} edge further out. That 126× gap is the whole explanation for
 * {@code moat-07} ({@code PatientService callers}) sitting at {@code recall = 0} through features 280,
 * 293 and 299.
 *
 * <p>A STATELESS pure function: given the snapshot, the resolved subjects, the priority seeds already
 * admitted, and the request's effective walk scope, it returns the additional priority-seed rows for
 * the members those subjects declare. It performs <b>no traversal</b> — the reverse walk stays depth-1
 * with an unchanged scope (FR-005); {@code declares} is read here as <em>seed selection</em> and is
 * never added to {@link GraphExpansionReranker#SCOPED_LINK_TYPES}.
 *
 * <p>Stage order (binding, plan D2):
 * {@code type-kind gate → declares fan-out → member-kind gate → dedup → per-subject degree ordering →
 * per-subject cap → aggregate cap}. Dedup runs before both caps so a duplicate never consumes a slot
 * (FR-009); the per-subject cap runs before the aggregate cap so one hub type cannot starve a
 * co-resolved subject.
 *
 * <p>Determinism (FR-011): the single total order {@code (in-scope reverse degree desc, artifactId
 * asc)} governs both bounded selections, so the output is byte-identical across runs. The order is
 * <b>scope-aware</b> — under inheritance-only expansion it ranks by {@code overrides} in-degree rather
 * than by {@code calls} in-degree, because ranking by the wrong degree spends the cap on members with
 * no reachable neighbour.
 */
public final class SubjectMemberSeedExpander {

    /** The {@code declares} link type (feature 075, {@code java-source}). Read forward, never walked. */
    public static final String DECLARES_LINK_TYPE = "declares";

    /**
     * Subject kinds that expand into members. Plugin-owned namespaced names read by core as constants —
     * the pattern feature 280 established with {@link GraphExpansionReranker#SCOPED_LINK_TYPES}, which
     * likewise names {@code injects} / {@code calls} / {@code tests} without depending on a plugin.
     */
    public static final Set<String> TYPE_KINDS =
            Set.of("java.class", "java.interface", "java.enum", "java.record", "java.annotation");

    /**
     * Member kinds worth seeding: of the six kinds the {@code declares} extractor emits, exactly these
     * two are ever the target of a {@code calls} edge (33,610 and 3,932 on the pinned corpus). Fields,
     * enum constants, record components and annotation members are targeted <b>zero</b> times, so
     * seeding one can only consume a bounded slot and one traversal for nothing.
     */
    public static final Set<String> SEEDABLE_MEMBER_KINDS = Set.of("java.method", "java.constructor");

    /** Per-subject bound: a hub type contributes at most this many member seeds. */
    public static final int MAX_MEMBERS_PER_SUBJECT = 10;

    /**
     * Aggregate bound across all subjects in one request. Binds before feature 299's five subjects ×
     * {@link #MAX_MEMBERS_PER_SUBJECT}, and equals the pre-existing
     * {@link GraphExpansionReranker#MAX_INJECTED}, so this feature adds no new unbounded dimension:
     * the response size is still decided by the 280 global cap.
     */
    public static final int AGGREGATE_MEMBER_SEED_CAP = 25;

    /** The total order for both bounded selections (FR-011). */
    private static final Comparator<MemberCandidate> TOTAL_ORDER =
            Comparator.comparingInt((MemberCandidate c) -> c.inScopeReverseDegree).reversed()
                    .thenComparing(c -> c.memberId);

    /**
     * Produce the member priority seeds.
     *
     * @param snapshot              the graph snapshot; {@code null} ⇒ empty result
     * @param subjects              the resolved subjects, in the resolver's own deterministic order
     *                              (resolution confidence desc, artifactId asc)
     * @param existingPrioritySeeds the subject priority seeds already admitted — a member that is also
     *                              one of these is not seeded twice and consumes one slot (FR-009)
     * @param effectiveScope        the request's effective reverse-walk scope; the in-scope reverse
     *                              degree is counted over exactly these link types. Empty ⇒ expansion
     *                              is off, so member seeding produces nothing.
     * @return the member seed rows, each carrying its parent <b>type's</b> artifact id in
     *         {@code seedSubjectId} so an injected neighbour is attributed to the subject the user
     *         named rather than to the member the walk started from (FR-013)
     */
    public List<RankedResult> expand(GraphSnapshot snapshot,
            List<SubjectSeedResolver.ResolvedSubject> subjects,
            List<RankedResult> existingPrioritySeeds,
            Set<String> effectiveScope) {
        if (snapshot == null || subjects == null || subjects.isEmpty()
                || effectiveScope == null || effectiveScope.isEmpty()) {
            return List.of();
        }

        // Dedup target (FR-009): every id already carried as a priority seed, plus every subject id, plus
        // every member retained so far. Seeded once, one slot.
        Set<String> claimed = new LinkedHashSet<>();
        if (existingPrioritySeeds != null) {
            for (RankedResult seed : existingPrioritySeeds) {
                claimed.add(seed.artifactId());
            }
        }
        for (SubjectSeedResolver.ResolvedSubject subject : subjects) {
            claimed.add(subject.artifactId());
        }

        List<MemberCandidate> retained = new ArrayList<>();
        for (SubjectSeedResolver.ResolvedSubject subject : subjects) {
            if (!TYPE_KINDS.contains(subject.kind())) {
                continue; // not a type — a method subject declares nothing (FR-002)
            }
            List<MemberCandidate> perSubject = new ArrayList<>();
            for (Link declares : snapshot.linksFrom(subject.artifactId())) {
                if (!DECLARES_LINK_TYPE.equals(declares.type())) {
                    continue;
                }
                String memberId = declares.targetId();
                if (claimed.contains(memberId)) {
                    continue; // already a subject, or already retained for another subject (FR-009)
                }
                Optional<Artifact> memberOpt = snapshot.artifact(memberId);
                if (memberOpt.isEmpty()) {
                    continue; // dangling declares target — drop, never fabricate
                }
                Artifact member = memberOpt.get();
                if (!SEEDABLE_MEMBER_KINDS.contains(member.kind())) {
                    continue; // FR-003: not a kind a `calls` edge can target
                }
                double score = clampScore(subject.confidence().weight() * confidenceWeight(declares));
                perSubject.add(new MemberCandidate(member, subject.artifactId(), score,
                        inScopeReverseDegree(snapshot, memberId, effectiveScope)));
            }
            perSubject.sort(TOTAL_ORDER);
            int kept = Math.min(MAX_MEMBERS_PER_SUBJECT, perSubject.size());
            for (int i = 0; i < kept; i++) {
                MemberCandidate candidate = perSubject.get(i);
                claimed.add(candidate.memberId); // a later subject must not re-seed the same member
                retained.add(candidate);
            }
        }

        // Aggregate cap, applied over the SAME total order globally rather than round-robin: a
        // round-robin would let a subject's two weak members displace a hub's strongest, and would make
        // the retained set depend on subject iteration order.
        retained.sort(TOTAL_ORDER);
        int capped = Math.min(AGGREGATE_MEMBER_SEED_CAP, retained.size());
        List<RankedResult> seeds = new ArrayList<>(capped);
        for (int i = 0; i < capped; i++) {
            seeds.add(retained.get(i).toSeedRow());
        }
        return List.copyOf(seeds);
    }

    /**
     * The FR-014 diagnostic outcome: {@code applied}, or the single highest-precedence reason it was not.
     *
     * @param applied true iff at least one member seed was produced
     * @param reason  null when applied; otherwise one of
     *                {@link SearchDiagnosticCodes#MEMBER_SEED_NOT_APPLIED_REASONS}
     */
    public record Outcome(boolean applied, String reason) {
    }

    /**
     * Decide the FR-014 outcome. A pure static function, deliberately evaluated by the caller
     * <b>outside</b> the snapshot gate: two of the five reasons ({@code expansion_off},
     * {@code snapshot_unavailable}) describe requests where that gate never opened, so an outcome
     * computed inside it could never report them — and a diagnostic that cannot describe the case it
     * exists for is worse than none.
     *
     * <p>Evaluated outermost-gate-first. When two causes hold at once the earlier wins, because
     * reporting the inner one sends a reader to fix a flag that would change nothing.
     *
     * @param controls          the effective controls; {@code memberSeed} is assumed on (the caller only
     *                          asks when it is)
     * @param snapshotAvailable whether a FRESH graph snapshot was resolved for this request
     * @param subjects          the resolved subjects, or null/empty when subject seeding did not run
     * @param memberSeeds       the seeds this expander produced
     */
    public static Outcome outcome(RetrievalControls controls,
            boolean snapshotAvailable, List<SubjectSeedResolver.ResolvedSubject> subjects,
            List<RankedResult> memberSeeds) {
        if (controls == null || (!controls.graphExpand() && !controls.implExpand())) {
            return new Outcome(false,
                    SearchDiagnosticCodes.MEMBER_SEED_REASON_EXPANSION_OFF);
        }
        if (!controls.subjectSeed()) {
            return new Outcome(false, SearchDiagnosticCodes.MEMBER_SEED_REASON_SUBJECT_SEED_OFF);
        }
        if (!snapshotAvailable) {
            return new Outcome(false, SearchDiagnosticCodes.MEMBER_SEED_REASON_SNAPSHOT_UNAVAILABLE);
        }
        boolean anyTypeSubject = false;
        if (subjects != null) {
            for (SubjectSeedResolver.ResolvedSubject subject : subjects) {
                if (TYPE_KINDS.contains(subject.kind())) {
                    anyTypeSubject = true;
                    break;
                }
            }
        }
        if (!anyTypeSubject) {
            return new Outcome(false, SearchDiagnosticCodes.MEMBER_SEED_REASON_NO_TYPE_SUBJECT);
        }
        if (memberSeeds == null || memberSeeds.isEmpty()) {
            return new Outcome(false, SearchDiagnosticCodes.MEMBER_SEED_REASON_NO_ELIGIBLE_MEMBER);
        }
        return new Outcome(true, null);
    }

    /**
     * The count of the member's incoming links whose type is in the request's effective walk scope —
     * i.e. how many neighbours this member could actually contribute if it were seeded.
     */
    private static int inScopeReverseDegree(GraphSnapshot snapshot, String memberId, Set<String> scope) {
        int degree = 0;
        for (Link incoming : snapshot.linksTo(memberId)) {
            if (scope.contains(incoming.type())) {
                degree++;
            }
        }
        return degree;
    }

    private static double confidenceWeight(Link link) {
        Confidence confidence = link.confidence();
        return confidence == null ? Confidence.HEURISTIC.weight() : confidence.weight();
    }

    private static double clampScore(double score) {
        if (score < 0.0) {
            return 0.0;
        }
        return Math.min(score, 1.0);
    }

    /** A seedable member with its parent subject, composed score and scope-aware ordering key. */
    private static final class MemberCandidate {
        private final Artifact member;
        private final String memberId;
        private final String parentSubjectId;
        private final double score;
        private final int inScopeReverseDegree;

        private MemberCandidate(Artifact member, String parentSubjectId, double score,
                int inScopeReverseDegree) {
            this.member = member;
            this.memberId = member.id();
            this.parentSubjectId = parentSubjectId;
            this.score = score;
            this.inScopeReverseDegree = inScopeReverseDegree;
        }

        /**
         * Materialize the priority-seed row. {@code seedSubjectId} carries the PARENT TYPE, not this
         * member: the reranker reads it back when stamping an injected neighbour (plan D4), so
         * provenance answers "which subject the user named brought this row in" rather than "which node
         * did the walk start from".
         */
        private RankedResult toSeedRow() {
            return new RankedResult(memberId, memberId, member.name(),
                    member.qualifiedName() == null ? "" : member.qualifiedName(),
                    MatchPhase.EXACT, 1, score, List.of("declares"), "", false, "member seed",
                    Confidence.EXACT, List.of(), member.kind(), null, null, null, null, null,
                    List.of(), 0, parentSubjectId);
        }
    }
}
