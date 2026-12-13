package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 335 — seed-discovery kind narrowing and seed arity, at the assembler seam.
 *
 * <p>Each case pins a distinct rule. Three pairs are required to fail <b>independently</b>, and the fixtures
 * below are built so that they can:
 *
 * <ul>
 *   <li><b>in-window vs out-of-window pushdown</b> ({@link #inWindowPushdownAnchorsOnTheAllowedKind} vs
 *       {@link #outOfWindowPushdownReachesAnArtifactBeyondTheUnnarrowedWindow}) — an implementation that
 *       filtered at seed <i>selection</i> instead of narrowing the search passes the first and fails the
 *       second. Without the second, the whole feature could false-green;</li>
 *   <li><b>exhausted vs partial exclusion</b> ({@link #exclusionExhaustingTheWindowYieldsAnHonestEmptyPacket}
 *       vs {@link #exclusionSkipsAndKeepsScanningWithinTheWindow}) — a take-first-three-then-strip
 *       implementation passes the first and fails the second;</li>
 *   <li><b>pushdown vs arity</b> — no arity case supplies a kind constraint and no kind case pins an arity.</li>
 * </ul>
 */
class RelatedContextSeedKindTest {

    private static final String GEN = "gen-335";

    // -----------------------------------------------------------------------------------------------
    // fixture helpers
    // -----------------------------------------------------------------------------------------------

    private static Artifact art(String id, String kind) {
        Evidence ev = new Evidence("java-source", "src/x.java", 1, 2, "c", "declaration", Confidence.EXACT);
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, id, "summary", "", "src/x.java", Map.of(), "java-source",
                GEN, List.of(ev));
    }

    /** A ranking of (id, kind) pairs: every artifact is indexed, and the ranking order is the search order. */
    private record Ranking(GraphSnapshot snapshot, RecordingSearchPort port) {
    }

    private static Ranking ranking(List<Map.Entry<String, String>> idsAndKinds) {
        List<Artifact> arts = new ArrayList<>();
        List<RankedResult> rows = new ArrayList<>();
        Map<String, String> kindById = new LinkedHashMap<>();
        int rank = 1;
        for (Map.Entry<String, String> e : idsAndKinds) {
            arts.add(art(e.getKey(), e.getValue()));
            rows.add(RankedResult.exact(e.getKey(), e.getKey(), rank++));
            kindById.put(e.getKey(), e.getValue());
        }
        return new Ranking(new GraphSnapshotStore().build(GEN, GEN, arts, List.of()),
                new RecordingSearchPort(rows, kindById));
    }

    /** Same as {@link #ranking} but the listed ids are NOT put in the snapshot, so they never resolve. */
    private static Ranking rankingWithUnresolvable(List<Map.Entry<String, String>> indexed,
                                                   List<Map.Entry<String, String>> unresolvableLeadingRows) {
        List<Artifact> arts = new ArrayList<>();
        List<RankedResult> rows = new ArrayList<>();
        Map<String, String> kindById = new LinkedHashMap<>();
        int rank = 1;
        for (Map.Entry<String, String> e : unresolvableLeadingRows) {
            rows.add(RankedResult.exact(e.getKey(), e.getKey(), rank++));
            kindById.put(e.getKey(), e.getValue());
        }
        for (Map.Entry<String, String> e : indexed) {
            arts.add(art(e.getKey(), e.getValue()));
            rows.add(RankedResult.exact(e.getKey(), e.getKey(), rank++));
            kindById.put(e.getKey(), e.getValue());
        }
        return new Ranking(new GraphSnapshotStore().build(GEN, GEN, arts, List.of()),
                new RecordingSearchPort(rows, kindById));
    }

    private static Map.Entry<String, String> row(String id, String kind) {
        return Map.entry(id, kind);
    }

    private static RelatedContextAssembler assembler(Ranking r) {
        return new RelatedContextAssembler(r.port(), r.snapshot(), null, new RelatedExpansionPolicy(),
                GEN, "index:" + GEN + ":" + GEN, "FRESH");
    }

    private static final String SEED_MARKER = "Discovered seed matching the prompt.";

    private static List<String> seedIds(RelatedContextResponse r) {
        return r.rankedResources().stream()
                .filter(res -> res.whyRelated().contains(SEED_MARKER))
                .map(RankedResource::artifactId)
                .toList();
    }

    private static final String CLASS_A = "java.class:a.Foo";
    private static final String METHOD_A = "java.method:a.Foo#load()";
    private static final String METHOD_B = "java.method:a.Bar#load()";
    private static final String TABLE_A = "db.table:foo";

    // ===============================================================================================
    // RC-005 case 1 + 1a — inclusion pushdown (TQ-006), and the inclusion set observed AT THE PORT.
    // ===============================================================================================

    @Test
    void inWindowPushdownAnchorsOnTheAllowedKind() {
        Ranking r = ranking(List.of(row(CLASS_A, "java.class"), row(METHOD_A, "java.method")));

        RelatedContextResponse unconstrained = assembler(r)
                .assemble(RelatedContextRequest.builder("load foo").build());
        // Asserted as a SET, not a sequence: packet order is the scorer's rank, not the seed-discovery
        // order, so pinning the order here would assert a contract the packet does not make.
        assertThat(seedIds(unconstrained))
                .as("fixture precondition: unconstrained, the java.class is among the packet's anchors — "
                        + "this is the behaviour the feature changes")
                .containsExactlyInAnyOrder(CLASS_A, METHOD_A);

        Ranking r2 = ranking(List.of(row(CLASS_A, "java.class"), row(METHOD_A, "java.method")));
        RelatedContextResponse constrained = assembler(r2)
                .assemble(RelatedContextRequest.builder("load foo")
                        .allowedKinds(List.of("java.method")).build());

        assertThat(seedIds(constrained))
                .as("with allowedKinds=[java.method] the class must not anchor the packet (FR-002)")
                .containsExactly(METHOD_A);
        assertThat(constrained.rankedResources().get(0).artifactId()).isEqualTo(METHOD_A);
    }

    @Test
    void theInclusionSetIsHandedToTheSearchExactly() {
        Ranking r = ranking(List.of(row(METHOD_A, "java.method")));
        assembler(r).assemble(RelatedContextRequest.builder("load foo")
                .allowedKinds(List.of("java.method", "test.junit.method")).build());

        assertThat(r.port().invocationCount()).isEqualTo(1);
        assertThat(r.port().allowedKinds(0))
                .as("the inclusion set must cross the port verbatim — a narrowing applied only after the "
                        + "search cannot reach an artifact outside its window (FR-001)")
                .containsExactlyInAnyOrder("java.method", "test.junit.method");
    }

    @Test
    void exclusionIsNeverHandedToTheSearch() {
        Ranking r = ranking(List.of(row(METHOD_A, "java.method")));
        assembler(r).assemble(RelatedContextRequest.builder("load foo")
                .excludedKinds(List.of("java.class")).build());

        assertThat(r.port().allowedKinds(0))
                .as("the port carries only narrowing the search can ENFORCE; the search has no "
                        + "kind-exclusion control, so excludedKinds must not cross it (contracts/seed-port.md)")
                .isEmpty();
    }

    // ===============================================================================================
    // RC-005 case 1b — out-of-window pushdown (TQ-007(b)). THE load-bearing falsification.
    // ===============================================================================================

    @Test
    void outOfWindowPushdownReachesAnArtifactBeyondTheUnnarrowedWindow() {
        // Ten java.class rows lead; the only java.method sits at rank 11. maxArtifacts=5 ⇒ the search is
        // asked for max(5,5)=5 rows, so unnarrowed the method is unreachable — it is not in the window at
        // all. Only a search that is itself narrowed can return it.
        List<Map.Entry<String, String>> rows = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            rows.add(row("java.class:a.Filler" + i, "java.class"));
        }
        rows.add(row(METHOD_A, "java.method"));

        RelatedContextResponse unconstrained = assembler(ranking(rows))
                .assemble(RelatedContextRequest.builder("load foo").maxArtifacts(5).build());
        assertThat(seedIds(unconstrained))
                .as("fixture precondition: the target method is NOT in the unnarrowed five-row window, so a "
                        + "selection-side filter could never produce it")
                .doesNotContain(METHOD_A);

        RelatedContextResponse constrained = assembler(ranking(rows))
                .assemble(RelatedContextRequest.builder("load foo").maxArtifacts(5)
                        .allowedKinds(List.of("java.method")).build());

        assertThat(seedIds(constrained))
                .as("narrowing the SEARCH must surface an artifact the unnarrowed window never returned — "
                        + "this is the only behaviour the port widening buys, and no post-filter can pass it")
                .containsExactly(METHOD_A);
    }

    // ===============================================================================================
    // RC-005 cases 2, 3, 3a — exclusion at seed selection, and its window bound.
    // ===============================================================================================

    @Test
    void excludedKindsDoNotAnchorTheDiscoveredPacket() {
        Ranking r = ranking(List.of(row(CLASS_A, "java.class"), row(METHOD_A, "java.method")));
        RelatedContextResponse response = assembler(r)
                .assemble(RelatedContextRequest.builder("load foo")
                        .excludedKinds(List.of("java.class")).build());

        assertThat(seedIds(response))
                .as("a discovered seed of an excluded kind must not anchor the packet (FR-003)")
                .containsExactly(METHOD_A);
    }

    @Test
    void exclusionExhaustingTheWindowYieldsAnHonestEmptyPacket() {
        // Every row inside the requested arity is excluded; an eligible artifact exists BELOW the window.
        List<Map.Entry<String, String>> rows = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            rows.add(row("java.class:a.Filler" + i, "java.class"));
        }
        rows.add(row(METHOD_A, "java.method"));

        Ranking r = ranking(rows);
        RelatedContextResponse response = assembler(r)
                .assemble(RelatedContextRequest.builder("load foo").maxArtifacts(5)
                        .excludedKinds(List.of("java.class")).build());

        assertThat(seedIds(response))
                .as("no seed survives — and the packet says so rather than widening the window (FR-008a)")
                .isEmpty();
        assertThat(r.port().invocationCount())
                .as("exactly one search: exhaustion must NOT trigger a widen-and-retry (FR-010)")
                .isEqualTo(1);
        assertThat(response.uncertainty().stream().map(UncertaintyNote::code))
                .as("an exhausted window is a low-signal packet, NOT a source-only one: typed artifacts did "
                        + "match, they were excluded")
                .contains("low_signal")
                .doesNotContain("source_only");
    }

    @Test
    void exclusionSkipsAndKeepsScanningWithinTheWindow() {
        // The three LEADING rows are excluded and an eligible artifact sits at rank 4, inside the window.
        // A take-first-three-then-strip implementation returns an empty packet here and passes the
        // exhaustion case above — which is exactly why both cases exist.
        Ranking r = ranking(List.of(
                row("java.class:a.Filler0", "java.class"),
                row("java.class:a.Filler1", "java.class"),
                row("java.class:a.Filler2", "java.class"),
                row(METHOD_A, "java.method")));

        RelatedContextResponse response = assembler(r)
                .assemble(RelatedContextRequest.builder("load foo").maxArtifacts(10)
                        .excludedKinds(List.of("java.class")).build());

        assertThat(seedIds(response))
                .as("selection must SKIP an excluded hit and keep scanning to the three-seed break, not "
                        + "truncate first and strip afterwards (FR-003a)")
                .containsExactly(METHOD_A);
    }

    // ===============================================================================================
    // RC-005 cases 4, 12 — inclusion and exclusion together.
    // ===============================================================================================

    @Test
    void inclusionAndExclusionOnDistinctKindsApplyAtTheirOwnStages() {
        Ranking r = ranking(List.of(row(CLASS_A, "java.class"), row(METHOD_A, "java.method"),
                row(TABLE_A, "db.table")));

        RelatedContextResponse response = assembler(r)
                .assemble(RelatedContextRequest.builder("load foo")
                        .allowedKinds(List.of("java.method", "db.table"))
                        .excludedKinds(List.of("db.table")).build());

        assertThat(r.port().allowedKinds(0))
                .as("only the inclusion set reaches the search")
                .containsExactlyInAnyOrder("java.method", "db.table");
        assertThat(seedIds(response))
                .as("db.table passes the search's inclusion filter and is then removed at seed selection")
                .containsExactly(METHOD_A);
    }

    @Test
    void whenAKindIsBothAllowedAndExcludedExclusionWins() {
        Ranking r = ranking(List.of(row(METHOD_A, "java.method"), row(TABLE_A, "db.table")));

        RelatedContextResponse response = assembler(r)
                .assemble(RelatedContextRequest.builder("load foo")
                        .allowedKinds(List.of("java.method"))
                        .excludedKinds(List.of("java.method")).build());

        assertThat(seedIds(response))
                .as("the conservative reading, matching applyKindFilters' own allow-then-exclude ordering")
                .isEmpty();
    }

    // ===============================================================================================
    // RC-005 case 5 — supplied seeds are exempt (FR-004).
    // ===============================================================================================

    @Test
    void suppliedSeedsAnchorRegardlessOfKindConstraintAndNoSearchRuns() {
        Ranking r = ranking(List.of(row(CLASS_A, "java.class"), row(METHOD_A, "java.method")));

        RelatedContextResponse response = assembler(r)
                .assemble(RelatedContextRequest.builder("load foo")
                        .seedArtifactIds(List.of(CLASS_A))
                        .allowedKinds(List.of("java.method")).build());

        assertThat(seedIds(response))
                .as("an id the caller supplied is a stronger statement of intent than a kind list from the "
                        + "same caller (FR-004)")
                .containsExactly(CLASS_A);
        assertThat(r.port().invocationCount())
                .as("supplied seeds bypass discovery entirely — no search runs")
                .isZero();
    }

    // ===============================================================================================
    // RC-005 case 9t — an unmatched/typo kind is honest, not exceptional (seed-port obligation 5).
    // ===============================================================================================

    @Test
    void aKindMatchingNothingYieldsAnHonestEmptyPacketAndNoException() {
        Ranking r = ranking(List.of(row(METHOD_A, "java.method")));

        RelatedContextResponse response = assembler(r)
                .assemble(RelatedContextRequest.builder("load foo")
                        .allowedKinds(List.of("java.methods")).build());

        assertThat(seedIds(response)).isEmpty();
        assertThat(response.rankedResources()).isEmpty();
        assertThat(r.port().allowedKinds(0))
                .as("no fuzzy kind matching and no 'did you mean' — the typo is passed through verbatim")
                .containsExactly("java.methods");
    }

    // ===============================================================================================
    // RC-005 case 11 — normalization gates BOTH the diagnostic and inertness.
    // ===============================================================================================

    @Test
    void blankAndDuplicateKindsAreNormalizedAway() {
        Ranking r = ranking(List.of(row(METHOD_A, "java.method"), row(METHOD_B, "java.method")));
        assembler(r).assemble(RelatedContextRequest.builder("load foo")
                .allowedKinds(List.of("java.method", "  java.method  ", "", "   ")).build());

        assertThat(r.port().allowedKinds(0))
                .as("blank entries dropped, duplicates collapsed, surrounding whitespace trimmed — mirroring "
                        + "QueryFilters' own compact constructor")
                .containsExactly("java.method");
    }

    @Test
    void anAllBlankKindConstraintBehavesExactlyAsNoConstraint() {
        Ranking constrained = ranking(List.of(row(CLASS_A, "java.class"), row(METHOD_A, "java.method")));
        RelatedContextResponse blank = assembler(constrained)
                .assemble(RelatedContextRequest.builder("load foo")
                        .allowedKinds(List.of("", "   ")).build());

        Ranking plain = ranking(List.of(row(CLASS_A, "java.class"), row(METHOD_A, "java.method")));
        RelatedContextResponse none = assembler(plain)
                .assemble(RelatedContextRequest.builder("load foo").build());

        assertThat(constrained.port().allowedKinds(0)).isEmpty();
        assertThat(seedIds(blank)).isEqualTo(seedIds(none));
        assertThat(blank.diagnostics().stream().map(DiagnosticNote::code))
                .as("a constraint that normalizes to empty must not announce a narrowing that did not happen")
                .doesNotContain("related.seed_kind_narrowed");
    }

    // ===============================================================================================
    // RC-005 case 7 — arity AT THE PORT, exactly. No kind constraint appears in these cases, which is
    // what keeps arity and pushdown independently failable (TQ-001).
    // ===============================================================================================

    @Test
    void theSeedSearchIsAskedForTheArityTheAssemblerComputes() {
        record Expectation(int requested, int expectedArity) {
        }
        for (Expectation e : List.of(new Expectation(3, 5), new Expectation(25, 25),
                new Expectation(100, 100))) {
            Ranking r = ranking(List.of(row(METHOD_A, "java.method")));
            assembler(r).assemble(RelatedContextRequest.builder("load foo")
                    .maxArtifacts(e.requested()).build());

            assertThat(r.port().arity(0))
                    .as("maxArtifacts=%d must reach the search as max(5, %d)=%d — the floor is only "
                            + "observable here, not through a real index (FR-007)",
                            e.requested(), e.requested(), e.expectedArity())
                    .isEqualTo(e.expectedArity());
        }
    }

    // ===============================================================================================
    // RC-005 case 7b — FR-005(b) blast radius. 320 measured this condition at ZERO across 66 roster
    // queries; that is a fact about that roster, not a proof the case cannot occur, so it is HELD.
    // ===============================================================================================

    @Test
    void threadingTheArityAddsAnchorsWhenFewerThanThreeOfTheFirstTwentyResolve() {
        // 22 leading rows that do NOT resolve to an indexed artifact, then two that do. At arity 20 the
        // window contains only unresolvable rows; at arity 25 it reaches the indexed ones.
        List<Map.Entry<String, String>> unresolvable = new ArrayList<>();
        for (int i = 0; i < 22; i++) {
            unresolvable.add(row("source:src/Filler" + i + ".java#1", "source"));
        }
        List<Map.Entry<String, String>> indexed = List.of(row(METHOD_A, "java.method"),
                row(METHOD_B, "java.method"));

        RelatedContextResponse atTwenty = assembler(rankingWithUnresolvable(indexed, unresolvable))
                .assemble(RelatedContextRequest.builder("load foo").maxArtifacts(20).build());
        RelatedContextResponse atTwentyFive = assembler(rankingWithUnresolvable(indexed, unresolvable))
                .assemble(RelatedContextRequest.builder("load foo").maxArtifacts(25).build());

        assertThat(seedIds(atTwenty))
                .as("at the pre-feature arity the window holds only unresolvable rows")
                .isEmpty();
        assertThat(seedIds(atTwentyFive))
                .as("threading the arity above 20 ADDS exactly these anchors — the enumerated exception "
                        + "FR-005(b) forbids assuming away")
                .containsExactly(METHOD_A, METHOD_B);
    }

    // ===============================================================================================
    // RC-005 case 13 — exactly one search per assembly (FR-010).
    // ===============================================================================================

    @Test
    void exactlyOneSearchRunsPerAssembly() {
        Ranking r = ranking(List.of(row(METHOD_A, "java.method"), row(METHOD_B, "java.method")));
        assembler(r).assemble(RelatedContextRequest.builder("load foo")
                .allowedKinds(List.of("java.method")).build());

        assertThat(r.port().invocationCount()).isEqualTo(1);
        assertThat(r.port().query(0)).isEqualTo("load foo");
    }

    // ===============================================================================================
    // Guard for the fixture itself: the recording double must actually enforce what it records, or
    // every case above would be measuring the double's courtesy rather than the assembler's behaviour.
    // ===============================================================================================

    @Test
    void theRecordingDoubleEnforcesTheInclusionSetItRecords() {
        Ranking r = ranking(List.of(row(CLASS_A, "java.class"), row(METHOD_A, "java.method")));
        List<RankedResult> narrowed =
                r.port().search("load foo", 10, Set.of("java.method")).postPolicyHits();

        assertThat(narrowed.stream().map(RankedResult::artifactId)).containsExactly(METHOD_A);
        assertThat(r.port().search("load foo", 1, Set.of()).postPolicyHits().size())
                .as("and it truncates to the requested arity, which is what makes an out-of-window fixture "
                        + "possible at all")
                .isEqualTo(1);
    }
}
