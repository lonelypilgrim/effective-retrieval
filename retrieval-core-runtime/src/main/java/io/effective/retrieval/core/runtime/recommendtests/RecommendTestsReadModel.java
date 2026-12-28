package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Feature 152 — the PURE {@code recommend_tests} composition root. Given a CHANGE-SET (a list of artifact ids
 * an agent plans to or has changed) it returns a tiered, confidence-labeled, deduped, bounded set of runnable
 * test recommendations, partitioned into {@link RecommendTestsResult#directEvidenceTests()}
 * ({@code call-evidence}+{@code class-naming}) and {@link RecommendTestsResult#extendedTests()}
 * (+{@code impact-radius}), with first-class {@link CoverageGap}s, run hints, two-cap truncation, and a
 * mandatory honesty {@code caveat}.
 *
 * <p>It is a NEW composition root, NOT a {@code FixContextReadModel}/{@code TestCoverageReadModel} extension
 * (both reject the multi-subject shape). It DELEGATES the per-artifact coverage walk to the existing
 * {@link TestCoverageReadModel#coverage(GraphSnapshot, String)} (the 118 sibling-join is correct — NOT
 * re-derived); for a {@code java.method} subject it issues a SECOND delegated {@code coverage(...)} call at
 * the resolved DECLARING CLASS id (gate-2 C1) and unions, so {@code class-naming} comes from the existing
 * mechanism. It adds the genuinely NEW computation: multi-artifact union/dedup with per-entry tiers;
 * evidence-kind tiering; a NEW bounded 1-hop type-filtered reverse helper for {@code impact-radius}; gaps;
 * the two output partitions; per-tier+total+two-cap counts; run hints.
 *
 * <p><b>No I/O, no state, deterministic</b> (FR-018): identical snapshot ⇒ byte-equal output regardless of
 * link insertion order. <b>Bounded read path</b> (FR-019): reads via {@code artifact}/{@code linksTo}/
 * {@code linksFrom} ONLY (+ the delegated {@code coverage}); {@code linksUnboundedScan()} is NEVER called.
 * <b>Plugin-first</b> (FR-001): references registered namespaced kind/link STRINGS only; imports NO
 * {@code io.effective.retrieval.plugin.*} package. <b>Tier honesty</b> (FR-005): carries the ACTUAL graph
 * confidence ({@code INFERRED}/{@code HEURISTIC}); NEVER stamps a synthetic {@code EXACT}.
 */
public final class RecommendTestsReadModel {

    // ===== Hard caps (constitution VI) =====
    public static final int MAX_ARTIFACT_IDS = 50;
    public static final int RADIUS_CAP = 50;
    public static final int DEFAULT_MAX_TESTS_PER_TIER = 50;
    public static final int RESPONSE_SIZE_CEILING = 262144;

    // ===== Registered namespaced kind/link STRINGS (plugin-first; no plugin import) =====
    static final String KIND_JAVA_METHOD = "java.method";
    static final String KIND_JAVA_CLASS = "java.class";
    static final String KIND_TEST_METHOD = "test.junit.method";
    static final String LINK_DECLARES = "declares";
    static final String LINK_CALLS = "calls";
    static final String LINK_CONFIGURED_AS = "configured_as";
    static final String LINK_INJECTS = "injects";

    /** Band by evidence-semantics banner tier (FR-006) THEN deterministic rank within the band (FR-009). */
    private static final Comparator<RecommendedTest> BANNER_THEN_RANK =
            Comparator.comparingInt((RecommendedTest t) -> t.tier().order())
                    .thenComparing(RecommendedTest.RANK_ORDER);

    private final TestCoverageReadModel coverage = new TestCoverageReadModel();

    /**
     * Compose the bounded recommendation for {@code artifactIds}. Never throws on degenerate inputs.
     *
     * @param snapshot        the active snapshot; null/empty → not-indexed envelope (the ONLY wholesale reject)
     * @param artifactIds     the change-set ids; null/empty/blank → validation.empty_artifact_ids; >50 after
     *                        dedup → validation.too_many_artifacts
     * @param includeExtended when false, the impact-radius tier / extendedTests set is NOT computed
     * @param maxTestsPerTier per-tier output cap (≤0 → default 50)
     */
    public RecommendTestsResult recommend(GraphSnapshot snapshot, List<String> artifactIds,
                                          boolean includeExtended, int maxTestsPerTier) {
        return new RecommendationResponsePacker().pack(materialize(snapshot, artifactIds, includeExtended, maxTestsPerTier));
    }

    /** Count-capped facts before any consumer's standalone or embedded delivery policy. */
    public RecommendTestsResult materialize(GraphSnapshot snapshot, List<String> artifactIds,
                                            boolean includeExtended, int maxTestsPerTier) {
        // Feature 235 (FR-003): only a truly unbound index (snapshot == null) is not_indexed (191 I-A); a
        // loaded-but-empty index (artifactCount() == 0) flows to the normal path, where the deduped
        // artifactIds resolve to nothing → honest empty coverage gaps (no findings), not a re-index loop trap.
        if (snapshot == null) {
            return envelope(RecommendTestsResult.STATUS_NOT_INDEXED, RecommendTestsResult.NOT_INDEXED_HINT);
        }
        List<String> deduped = dedup(artifactIds);
        if (deduped.isEmpty()) {
            return envelope(RecommendTestsResult.STATUS_EMPTY_ARTIFACT_IDS,
                    RecommendTestsResult.EMPTY_ARTIFACT_IDS_HINT);
        }
        if (deduped.size() > MAX_ARTIFACT_IDS) {
            return envelope(RecommendTestsResult.STATUS_TOO_MANY_ARTIFACTS,
                    RecommendTestsResult.TOO_MANY_ARTIFACTS_HINT);
        }
        int perTierCap = maxTestsPerTier <= 0 ? DEFAULT_MAX_TESTS_PER_TIER : maxTestsPerTier;

        // Accumulate per-test rows keyed by testId. The banner tier is the strongest across the change-set;
        // each covered artifact contributes a per-entry tier (gate-2 I2). Direct tiers (call-evidence,
        // class-naming) and the radius tier are accumulated together, then partitioned at assembly.
        Map<String, TestRow> rows = new LinkedHashMap<>();
        List<CoverageGap> gaps = new ArrayList<>();
        RadiusAccumulator radius = new RadiusAccumulator();
        // Coverable subjects whose tier(s) ultimately yield zero recommended tests → no-test-link gaps. A
        // subject covered ONLY via impact-radius is NOT a gap (it appears in some test's coversArtifacts), so
        // gap resolution waits until after the radius pass.
        Set<String> coverableSubjects = new LinkedHashSet<>();

        for (String id : deduped) {
            Optional<Artifact> artifact = snapshot.artifact(id);
            if (artifact.isEmpty()) {
                gaps.add(CoverageGap.notIndexed(id));
                continue;
            }
            String kind = artifact.get().kind();
            if (!KIND_JAVA_METHOD.equals(kind) && !KIND_JAVA_CLASS.equals(kind)) {
                gaps.add(CoverageGap.kindNotCoverable(id));
                continue;
            }
            coverableSubjects.add(id);
            // Per-subject direct test ids — used to subtract the subject's own direct tiers from impact-radius.
            Set<String> directTestIds = new LinkedHashSet<>();
            collectDirect(snapshot, id, kind, rows, directTestIds);
            if (includeExtended) {
                radius.observe(id, reverseRadius(snapshot, id), directTestIds);
            }
        }

        // Expand the radius (bounded, after subtracting each subject's direct tiers) into impact-radius rows.
        if (includeExtended) {
            radius.expand(snapshot, this, rows);
        }

        // A coverable subject with NO covering test in any tier → no-test-link gap (resolved after radius).
        Set<String> coveredSubjects = new LinkedHashSet<>();
        for (TestRow row : rows.values()) {
            coveredSubjects.addAll(row.coverageByArtifact.keySet());
        }
        for (String id : coverableSubjects) {
            if (!coveredSubjects.contains(id)) {
                gaps.add(CoverageGap.noTestLink(id));
            }
        }

        return assemble(snapshot, deduped, rows, gaps, includeExtended, perTierCap,
                radius.truncated(), radius.omitted());
    }

    // ===== direct tiers (call-evidence + class-naming) =====

    /**
     * Collect the {@code call-evidence}+{@code class-naming} tests covering {@code id}. For a
     * {@code java.method} subject, delegates {@code coverage(methodId)} (the method walk) AND a SECOND
     * {@code coverage(declaringClassId)} call (gate-2 C1), unioning the two. For a {@code java.class} subject,
     * delegates {@code coverage(classId)} (class-naming + class-targeted call-evidence; NO declared-method
     * fan-out, gate-2 I4). Records the covering test ids into {@code directTestIds} for radius subtraction.
     */
    private void collectDirect(GraphSnapshot snapshot, String id, String kind,
                               Map<String, TestRow> rows, Set<String> directTestIds) {
        // The subject's OWN coverage view (method walk for a java.method; for a java.class the 207 class view
        // unions declared-member call-evidence — gate-2 I4 forbids that fan-out here, so the class subject is
        // restricted to the class-naming tier below).
        TestCoverageView ownView = coverage.coverage(snapshot, id);
        boolean classSubject = KIND_JAVA_CLASS.equals(kind);
        applyCoverage(ownView, id, rows, directTestIds, classSubject);
        if (KIND_JAVA_METHOD.equals(kind)) {
            String declaringClassId = declaringClassId(snapshot, id);
            if (declaringClassId != null) {
                // gate-2 C1: a SECOND delegated coverage call at the declaring class id (existing mechanism),
                // unioned with the method walk — NOT a re-derived join. Restricted to the class-naming tier so
                // the 207 declared-member call-evidence union does NOT fan sibling-method tests in (FR-015).
                TestCoverageView classView = coverage.coverage(snapshot, declaringClassId);
                applyCoverage(classView, id, rows, directTestIds, true);
            }
        }
    }

    /**
     * Map a delegated {@link TestCoverageView} (direction covered_by) onto per-test rows for subject
     * {@code id}. When {@code namingOnly} is true (the class-direction delegation), only {@code naming-only}
     * entries are credited — the 207 declared-member call-evidence union surfaced on a {@code java.class}
     * view is NOT fanned into recommend_tests (gate-2 I4 / FR-015).
     */
    private void applyCoverage(TestCoverageView view, String subjectId, Map<String, TestRow> rows,
                               Set<String> directTestIds, boolean namingOnly) {
        if (view == null || !view.indexed()) {
            return;
        }
        for (CoverageEntry entry : view.entries()) {
            if (!KIND_TEST_METHOD.equals(entry.targetKind())) {
                continue; // covering artifacts are restricted to test.junit.method (FR-014).
            }
            if (namingOnly && !TestCoverageView.EVIDENCE_NAMING.equals(entry.evidence())) {
                continue; // gate-2 I4 / FR-015: no declared-member call-evidence fan-out from the class view.
            }
            String testId = entry.targetId();
            if (testId.equals(subjectId)) {
                continue; // never credit a test as covering its own same_method_as sibling (FR-014).
            }
            Tier tier = TestCoverageView.EVIDENCE_CALL.equals(entry.evidence())
                    ? Tier.CALL_EVIDENCE : Tier.CLASS_NAMING;
            TestRow row = rows.computeIfAbsent(testId, TestRow::new);
            row.addCoverage(subjectId, tier, entry.confidence());
            directTestIds.add(testId);
        }
    }

    // ===== the NEW bounded 1-hop type-filtered reverse helper (gate-2 I1) =====

    /**
     * The 1-hop type-filtered INBOUND reverse-dependency set of {@code subjectId} (FR-007, gate-2 I1):
     * {@code snapshot.linksTo(subjectId)} filtered to inbound link types {@code calls}/{@code configured_as}/
     * {@code injects} (EXCLUDES {@code declares}/{@code tests}/{@code same_method_as}/{@code configures}),
     * taking {@code link.sourceId()} as the dependent node + the link confidence. Each hop is a bounded
     * {@code linksTo} query — NEVER {@code linksUnboundedScan()}. Returns nodes in a deterministic id order.
     * Does NOT reuse {@code GraphTraversalService.findImpacted} (cannot type-filter).
     */
    /**
     * The raw (uncapped) size of {@code subjectId}'s 1-hop type-filtered reverse radius — exposed for the
     * assume-gated corpus probe (the {@code getPatientService} raw=222 pin). Bounded ({@code linksTo} only).
     */
    public int reverseRadiusSize(GraphSnapshot snapshot, String subjectId) {
        return reverseRadius(snapshot, subjectId).size();
    }

    List<RadiusNode> reverseRadius(GraphSnapshot snapshot, String subjectId) {
        Map<String, Confidence> byId = new LinkedHashMap<>();
        for (Link link : snapshot.linksTo(subjectId)) {
            String type = link.type();
            if (!LINK_CALLS.equals(type) && !LINK_CONFIGURED_AS.equals(type) && !LINK_INJECTS.equals(type)) {
                continue;
            }
            String dependentId = link.sourceId();
            if (dependentId.equals(subjectId)) {
                continue;
            }
            // keep the STRONGER (min-rank) confidence if a node is reached by more than one qualifying link.
            byId.merge(dependentId, link.confidence(),
                    (a, b) -> a.ordinal() <= b.ordinal() ? a : b);
        }
        List<RadiusNode> nodes = new ArrayList<>();
        for (Map.Entry<String, Confidence> e : byId.entrySet()) {
            nodes.add(new RadiusNode(e.getKey(), e.getValue()));
        }
        nodes.sort(Comparator.comparing(RadiusNode::id));
        return nodes;
    }

    /** The declaring type id of {@code methodId} via the inbound {@code declares} edge ({@code type→member}). */
    private static String declaringClassId(GraphSnapshot snapshot, String methodId) {
        for (Link link : snapshot.linksTo(methodId)) {
            if (LINK_DECLARES.equals(link.type())) {
                return link.sourceId();
            }
        }
        return null;
    }

    // ===== materialization: partition, rank and count-cap =====

    private RecommendTestsResult assemble(GraphSnapshot snapshot, List<String> changeSet,
                                          Map<String, TestRow> rows, List<CoverageGap> gaps,
                                          boolean includeExtended, int perTierCap,
                                          boolean radiusTruncated, int radiusOmitted) {
        List<RecommendedTest> direct = new ArrayList<>();
        List<RecommendedTest> extended = new ArrayList<>();
        for (TestRow row : rows.values()) {
            RecommendedTest test = row.toRecommended(snapshot);
            if (test.tier() == Tier.IMPACT_RADIUS) {
                extended.add(test);
            } else {
                direct.add(test);
            }
        }
        // Band by evidence-semantics tier FIRST (FR-006: call-evidence before class-naming), then RANK_ORDER
        // within each tier band (FR-009). extendedTests is a single impact-radius band.
        direct.sort(BANNER_THEN_RANK);
        extended.sort(BANNER_THEN_RANK);

        // Per-tier OUTPUT cap (gate-2 O1: distinct from the input radius cap). The two partitions are capped by
        // banner tier: directEvidenceTests caps the call-evidence + class-naming bands; extendedTests caps the
        // impact-radius band. Omitted counts are reported per tier (never silent).
        Map<String, Integer> omittedByTier = new TreeMap<>();
        List<RecommendedTest> directKept = capByBanner(direct, perTierCap, omittedByTier);
        List<RecommendedTest> extendedKept = includeExtended
                ? capByBanner(extended, perTierCap, omittedByTier) : List.of();

        Map<String, Integer> countsByTier = new TreeMap<>();
        for (RecommendedTest t : directKept) {
            countsByTier.merge(t.tier().label(), 1, Integer::sum);
        }
        for (RecommendedTest t : extendedKept) {
            countsByTier.merge(t.tier().label(), 1, Integer::sum);
        }
        int totalDistinct = directKept.size() + extendedKept.size();
        int omittedCount = omittedByTier.values().stream().mapToInt(Integer::intValue).sum();
        boolean truncated = omittedCount > 0;
        // A diagnostic locator is emitted whenever EITHER cap fired (output OR input radius cap, gate-2 O1).
        String followup = (truncated || radiusTruncated) ? followupHandle(directKept, extendedKept) : null;

        List<CoverageGap> sortedGaps = new ArrayList<>(gaps);
        sortedGaps.sort(Comparator.comparing(CoverageGap::artifactId));

        RecommendTestsResult result = new RecommendTestsResult(RecommendTestsResult.STATUS_OK, null,
                changeSet, directKept, extendedKept, sortedGaps, countsByTier, totalDistinct, omittedByTier,
                truncated, omittedCount, radiusTruncated, radiusOmitted, followup, RecommendTestsResult.CAVEAT,
                snapshot.artifactGenerationId(), snapshot.graphGenerationId());
        // Feature 156 (G2-H2/G2.5-M1, OBSERVABILITY-ONLY): a degenerate-scoreBasis packingEvidence on the
        // EXISTING per-tier count-cap truncation. RANK_ORDER is UNCHANGED — NO P inserted, NO reorder. The
        // dropped set = everything ranked beyond the per-tier cap (direct + extended minus the kept).
        if (truncated) {
            List<RecommendedTest> dropped = new ArrayList<>(direct);
            dropped.addAll(extended);
            dropped.removeAll(directKept);
            dropped.removeAll(extendedKept);
            result = result.withPackingEvidence(degenerateEvidence(directKept, extendedKept, dropped,
                    omittedCount, 0));
        }
        return result;
    }

    private static List<RecommendedTest> capByBanner(List<RecommendedTest> sorted, int cap,
                                                     Map<String, Integer> omittedByTier) {
        Map<Tier, Integer> kept = new LinkedHashMap<>();
        List<RecommendedTest> out = new ArrayList<>();
        for (RecommendedTest t : sorted) {
            int n = kept.getOrDefault(t.tier(), 0);
            if (n < cap) {
                out.add(t);
                kept.put(t.tier(), n + 1);
            } else {
                omittedByTier.merge(t.tier().label(), 1, Integer::sum);
            }
        }
        return out;
    }

    private static String followupHandle(List<RecommendedTest> direct, List<RecommendedTest> extended) {
        List<RecommendedTest> all = new ArrayList<>(direct);
        all.addAll(extended);
        if (all.isEmpty()) {
            return null;
        }
        return "after=" + all.get(all.size() - 1).testId();
    }

    /**
     * Feature 156 (G2-H4/G2.5-M1, OBSERVABILITY-ONLY) — the DEGENERATE-{@code scoreBasis} evidence for
     * recommend_tests' existing per-tier truncation. recommend_tests is one-entry-per-test (multiplicity ≡ 1)
     * and its {@code RANK_ORDER} already ends in {@code confidenceRank}, so the basis is NEVER
     * {@code "multiplicity"}: {@code "confidence"} when ≥1 band varies across the truncated set, else
     * {@code "none"}. {@code topDropped[].score} is the dropped test's integer {@code confidenceRank}.
     */
    private static PackingEvidence degenerateEvidence(List<RecommendedTest> directKept,
            List<RecommendedTest> extendedKept, List<RecommendedTest> dropped, int omitted, int byteTrimmed) {
        java.util.Set<Integer> bands = new java.util.HashSet<>();
        List<RecommendedTest> kept = new ArrayList<>(directKept);
        kept.addAll(extendedKept);
        for (RecommendedTest t : kept) {
            bands.add(RecommendedTest.confidenceRank(t.confidence()));
        }
        for (RecommendedTest t : dropped) {
            bands.add(RecommendedTest.confidenceRank(t.confidence()));
        }
        boolean varies = bands.size() > 1;
        PackingEvidence.Builder b = PackingEvidence.builder(varies ? "confidence" : "none")
                .truncated(true).kept(kept.size()).dropped(omitted).byteTrimmed(byteTrimmed);
        for (RecommendedTest t : dropped) {
            b.addDropped(t.testId(), RecommendedTest.confidenceRank(t.confidence()));
        }
        if (varies) {
            if (!kept.isEmpty()) {
                b.minKeptScore(RecommendedTest.confidenceRank(kept.get(kept.size() - 1).confidence()));
            }
            if (!dropped.isEmpty()) {
                int max = dropped.stream().mapToInt(t -> RecommendedTest.confidenceRank(t.confidence())).min()
                        .orElse(0); // lower rank == higher confidence; the boundary dropped is the best-ranked
                b.maxDroppedScore(max);
            }
        }
        return b.build();
    }


    // ===== run-hint derivation (FR-010, gate-3 O5) =====

    /**
     * The relative module PATH = the prefix of {@code sourceLocation} (the test artifact's evidence/source
     * path) up to the first {@code /src/} segment (e.g. {@code api}, {@code test-suite/module/api}); null when
     * there is no {@code /src/}. NEVER reads {@code Artifact.module()} (uniformly {@code "root"}, gate-3 O5).
     */
    static String moduleOf(String sourcePath) {
        if (sourcePath == null || sourcePath.isBlank()) {
            return null;
        }
        int idx = sourcePath.indexOf("/src/");
        if (idx <= 0) {
            return null;
        }
        return sourcePath.substring(0, idx);
    }

    static String command(String module, String selector) {
        if (module == null || selector == null) {
            return null;
        }
        return "./mvnw -pl " + module + " test -Dtest=" + selector;
    }

    static String selector(String testClass, String method) {
        String simple = simpleName(testClass);
        if (simple == null || method == null || method.isBlank()) {
            return null;
        }
        return simple + "#" + method;
    }

    private static String simpleName(String fqn) {
        if (fqn == null || fqn.isBlank()) {
            return null;
        }
        int dot = fqn.lastIndexOf('.');
        return dot >= 0 ? fqn.substring(dot + 1) : fqn;
    }

    // ===== helpers + envelopes =====

    private static List<String> dedup(List<String> ids) {
        Set<String> seen = new LinkedHashSet<>();
        if (ids != null) {
            for (String id : ids) {
                if (id != null && !id.isBlank()) {
                    seen.add(id.trim());
                }
            }
        }
        return new ArrayList<>(seen);
    }

    private static RecommendTestsResult envelope(String status, String hint) {
        return new RecommendTestsResult(status, hint, List.of(), List.of(), List.of(), List.of(),
                Map.of(), 0, Map.of(), false, 0, false, 0, null, null, null, null);
    }

    /** Weaker (higher-ordinal) of two confidences (FR-005 impact-radius rule). */
    static String weaker(String a, Confidence b) {
        Confidence ca = parseConfidence(a);
        return ca.ordinal() >= b.ordinal() ? ca.name() : b.name();
    }

    private static Confidence parseConfidence(String name) {
        try {
            return Confidence.valueOf(name);
        } catch (RuntimeException ex) {
            return Confidence.HEURISTIC;
        }
    }

    // ===== per-test accumulator =====

    /** A mutable accumulator for ONE covering test across the whole change-set (deduped by testId). */
    static final class TestRow {
        final String testId;
        // per covered subject → the STRONGEST tier that subject is covered at (cross-walk precedence, gate-3 I3).
        final Map<String, Tier> coverageByArtifact = new LinkedHashMap<>();
        final Map<String, String> confidenceByArtifact = new LinkedHashMap<>();

        TestRow(String testId) {
            this.testId = testId;
        }

        void addCoverage(String artifactId, Tier tier, String confidence) {
            Tier existing = coverageByArtifact.get(artifactId);
            if (existing == null || tier.order() < existing.order()) {
                // cross-walk precedence (gate-3 I3): a call-evidence entry SUPPRESSES a weaker class-naming
                // entry for the SAME subject — a single CoversEntry at the strongest tier, not double-listed.
                coverageByArtifact.put(artifactId, tier);
                confidenceByArtifact.put(artifactId, confidence);
            }
        }

        Tier bannerTier() {
            Tier banner = null;
            for (Tier t : coverageByArtifact.values()) {
                banner = Tier.strongest(banner, t);
            }
            return banner;
        }

        /** The confidence carried on the banner — the confidence of a strongest-tier covered artifact. */
        String bannerConfidence() {
            Tier banner = bannerTier();
            for (Map.Entry<String, Tier> e : coverageByArtifact.entrySet()) {
                if (e.getValue() == banner) {
                    return confidenceByArtifact.get(e.getKey());
                }
            }
            return Confidence.HEURISTIC.name();
        }

        RecommendedTest toRecommended(GraphSnapshot snapshot) {
            // coversArtifacts deterministically ordered by artifactId.
            List<CoversEntry> covers = new ArrayList<>();
            List<String> ids = new ArrayList<>(coverageByArtifact.keySet());
            ids.sort(Comparator.naturalOrder());
            for (String id : ids) {
                covers.add(new CoversEntry(id, coverageByArtifact.get(id)));
            }
            Optional<Artifact> art = snapshot.artifact(testId);
            String testClass = art.map(RecommendTestsReadModel::runnableFqn).orElse(null);
            String method = art.map(Artifact::name).orElse(null);
            String sourcePath = art.map(RecommendTestsReadModel::sourcePathOf).orElse(null);
            String selector = selector(testClass, method);
            String module = moduleOf(sourcePath);
            String command = command(module, selector);
            // Advisory IT-suffix name hint (string heuristic only, O-2): set when EITHER the test class FQN or
            // the method name ends in "IT" (the Maven failsafe integration-test naming convention).
            boolean itSuffix = (testClass != null && testClass.endsWith("IT"))
                    || (method != null && method.endsWith("IT"));
            String itHint = itSuffix ? "IT-suffix: may be an integration test" : null;
            return new RecommendedTest(testId, testClass, method, selector, bannerTier(), bannerConfidence(),
                    covers, sourcePath, module, command, itHint);
        }
    }

    /** Select the runnable container only when the exact declaring owner corroborates it. */
    private static String runnableFqn(Artifact testArtifact) {
        String owner = io.effective.retrieval.core.runtime.idutil.EnclosingClassIds
                .enclosingClassFqn(testArtifact.id());
        if (testArtifact.fields().get("testClass") instanceof String runnable && !runnable.isBlank()
                && owner != null && owner.equals(testArtifact.fields().get("declaringType"))
                && owner.startsWith(runnable + ".")) return runnable;
        return owner;
    }

    static String sourcePathOf(Artifact artifact) {
        if (artifact.sourceLocation() != null && !artifact.sourceLocation().isBlank()) {
            return artifact.sourceLocation();
        }
        for (Evidence ev : artifact.evidence()) {
            if (ev.sourcePath() != null && !ev.sourcePath().isBlank()) {
                return ev.sourcePath();
            }
        }
        return null;
    }

    /** One reverse-radius node + the confidence of the qualifying inbound link. */
    record RadiusNode(String id, Confidence confidence) {
    }

    /**
     * Accumulates each change-set SUBJECT's 1-hop type-filtered reverse radius. An {@code impact-radius} test
     * covers the SUBJECT (a change-set member, at impact-radius tier) — it is a test exercising one of the
     * subject's callers (the radius node), most likely to break when the subject changes. Per subject, tests
     * already covering it DIRECTLY are subtracted (C-1: impact-radius lists only NEW tests for that subject).
     */
    static final class RadiusAccumulator {
        // subjectId → (radiusNodeId → confidence of the qualifying inbound radius link).
        private final Map<String, Map<String, Confidence>> radiiBySubject = new LinkedHashMap<>();
        // subjectId → the test ids already covering it directly (call-evidence/class-naming) to subtract.
        private final Map<String, Set<String>> directBySubject = new LinkedHashMap<>();
        private boolean truncated;
        private int omitted;

        void observe(String subjectId, List<RadiusNode> nodes, Set<String> subjectDirectTestIds) {
            directBySubject.computeIfAbsent(subjectId, k -> new LinkedHashSet<>())
                    .addAll(subjectDirectTestIds);
            Map<String, Confidence> radius =
                    radiiBySubject.computeIfAbsent(subjectId, k -> new LinkedHashMap<>());
            for (RadiusNode node : nodes) {
                if (node.id().equals(subjectId)) {
                    continue; // a self-loop caller is not a distinct radius node.
                }
                radius.merge(node.id(), node.confidence(), (a, b) -> a.ordinal() <= b.ordinal() ? a : b);
            }
        }

        void expand(GraphSnapshot snapshot, RecommendTestsReadModel model, Map<String, TestRow> rows) {
            for (Map.Entry<String, Map<String, Confidence>> e : radiiBySubject.entrySet()) {
                String subjectId = e.getKey();
                Set<String> directTestIds = directBySubject.getOrDefault(subjectId, Set.of());
                // input radius cap (gate-2 O1): trim THIS subject's radius to RADIUS_CAP deterministically by
                // id BEFORE expanding each node to its tests.
                List<String> nodeIds = new ArrayList<>(e.getValue().keySet());
                nodeIds.sort(Comparator.naturalOrder());
                if (nodeIds.size() > RADIUS_CAP) {
                    truncated = true;
                    omitted += nodeIds.size() - RADIUS_CAP;
                    nodeIds = nodeIds.subList(0, RADIUS_CAP);
                }
                for (String nodeId : nodeIds) {
                    Confidence radiusConf = e.getValue().get(nodeId);
                    TestCoverageView view = model.coverage.coverage(snapshot, nodeId);
                    if (view == null || !view.indexed()) {
                        continue;
                    }
                    for (CoverageEntry entry : view.entries()) {
                        if (!KIND_TEST_METHOD.equals(entry.targetKind())) {
                            continue;
                        }
                        if (!TestCoverageView.EVIDENCE_CALL.equals(entry.evidence())) {
                            continue; // impact-radius uses the call-evidence mechanic only.
                        }
                        String testId = entry.targetId();
                        if (directTestIds.contains(testId)) {
                            continue; // subtract THIS subject's own direct tiers (C-1).
                        }
                        // confidence = weaker of (radius link, coverage link) (FR-005).
                        String conf = weaker(entry.confidence(), radiusConf);
                        TestRow row = rows.computeIfAbsent(testId, TestRow::new);
                        // the test covers the SUBJECT (change-set member) at the impact-radius tier.
                        row.addCoverage(subjectId, Tier.IMPACT_RADIUS, conf);
                    }
                }
            }
        }

        boolean truncated() {
            return truncated;
        }

        int omitted() {
            return omitted;
        }
    }
}
