package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.graph.snapshot.SnapshotColumnHeapWalker.Cardinality;
import io.effective.retrieval.graph.snapshot.SnapshotColumnHeapWalker.Census;
import io.effective.retrieval.graph.snapshot.SnapshotColumnHeapWalker.CensusRun;
import io.effective.retrieval.graph.snapshot.SnapshotColumnHeapWalker.ColumnRow;
import io.effective.retrieval.graph.snapshot.SnapshotColumnHeapWalker.LineItem;
import io.effective.retrieval.graph.snapshot.SnapshotColumnHeapWalker.Options;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 342 (ROADMAP #172) — the CI-bound behaviour of the snapshot column heap census, on tiny
 * in-process snapshots. No OpenMRS corpus, no on-disk fixture (and therefore nothing that
 * {@code ProjectProfileLoader.shouldExclude} would skip, {@code ProjectProfileLoader.java:267-272}).
 *
 * <p>The whole feature is a measurement, so these tests exist to stop the measurement lying. Each
 * one names the false green it prevents.
 *
 * <p>{@code @Sequential} for the same reason as the probe: JOL's {@code VM.current()} /
 * {@code InstrumentationSupport.instance()} are unsynchronised lazy singletons over a process-global
 * self-attach, and parent Surefire runs test classes concurrently ({@code pom.xml:356-357}).
 *
 * <p><b>Why that is sufficient across classes, not merely within one</b> (both merge reviewers
 * raised this on 2026-08-15, each assuming Surefire-level parallelism): parallelism here is
 * <em>JUnit Jupiter's</em> — {@code junit.jupiter.execution.parallel.mode.classes.default=concurrent}
 * with {@code mode.default=same_thread} ({@code pom.xml:355-357}). {@code @Sequential} is
 * {@code @Tag("sequential")} + {@code @Isolated} ({@code Sequential.java:38-39}), and Jupiter's
 * {@code @Isolated} isolates the annotated class from <em>all other test classes</em>, not just its
 * own methods. All three JOL-using classes in this module carry it, and they share one JVM fork, so
 * no two of them can drive the self-attach concurrently. A {@code @ResourceLock} would be
 * redundant. Should the module ever move to Surefire-level {@code parallel}, {@code @Isolated}
 * would stop applying and a real lock would be required.
 */
@Sequential
@DisplayName("342 snapshot column heap census (CI-bound synthetics)")
class SnapshotColumnHeapCensusTest {

    /** The 28 columns at {@code InMemoryGraphSnapshot.java:55-96}, in source declaration order. */
    private static final List<String> EXPECTED_COLUMNS = List.of(
            "idTable", "idToHandle",
            "forwardOffsets", "forwardNeighbors", "reverseOffsets", "reverseNeighbors",
            "artifactKinds", "artifactModules", "artifactNames", "artifactQualifiedNames",
            "artifactSummaries", "artifactSourceLocations", "artifactFields", "artifactProducers",
            "artifactGenerationIds", "artifactEvidence",
            "linkIds", "linkSourceHandles", "linkTargetHandles", "linkTypes", "linkConfidences",
            "linkReasons", "linkFields", "linkProducers", "linkGenerationIds", "linkEvidence",
            "firstAtSource", "nextAtSource");

    /** The 14 {@code String[]} columns that carry FR-006 N/D/C. */
    private static final List<String> STRING_ARRAY_COLUMNS = List.of(
            "idTable", "artifactKinds", "artifactModules", "artifactNames", "artifactQualifiedNames",
            "artifactSummaries", "artifactSourceLocations", "artifactProducers",
            "artifactGenerationIds", "linkIds", "linkTypes", "linkReasons", "linkProducers",
            "linkGenerationIds");

    private static final List<String> EXPECTED_RESIDUAL_LINE_ITEMS = List.of(
            "schemaVersion", "artifactGenerationId", "graphGenerationId", "droppedLinks",
            "instance header", "jvm-shared (excluded)");

    // ===========================================================================================
    // T007 / T008 — table shape, and where the column set comes from
    // ===========================================================================================

    @Test
    @DisplayName("T007 SC-001: 28 column rows in declaration order + one closed residual bucket")
    void censusHasTwentyEightColumnsAndOneClosedResidualBucket() {
        CensusRun run = SnapshotColumnHeapWalker.run(twoArtifactSnapshot());
        Census census = run.census();

        assertThat(census.columns()).extracting(ColumnRow::name)
                .containsExactlyElementsOf(EXPECTED_COLUMNS);
        assertThat(census.residualBucketName()).isEqualTo("unattributed residual");
        assertThat(census.residualLineItems()).extracting(LineItem::name)
                .containsExactlyElementsOf(EXPECTED_RESIDUAL_LINE_ITEMS);

        // FR-009: searchableText is not an instance field (InMemoryGraphSnapshot.java:82). A row for
        // it is a spec defect, so assert its absence on BOTH levels of the table.
        assertThat(census.columns()).extracting(ColumnRow::name).doesNotContain("searchableText");
        assertThat(census.residualLineItems()).extracting(LineItem::name)
                .doesNotContain("searchableText");

        // Every row carries a byte figure; none is negative.
        assertThat(census.columns()).allSatisfy(r -> assertThat(r.exclusiveBytes()).isNotNegative());
        assertThat(census.residualLineItems())
                .allSatisfy(r -> assertThat(r.exclusiveBytes()).isNotNegative());
    }

    @Test
    @DisplayName("T008: columns are getDeclaredFields() MINUS the four named residual fields")
    void columnSetIsDerivedByReflectionMinusExactlyTheFourResidualFields() {
        List<String> declared = new ArrayList<>();
        for (Field f : InMemoryGraphSnapshot.class.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && !f.isSynthetic()) {
                declared.add(f.getName());
            }
        }

        // The walker derives; this test pins. A 29th field of ANY visibility lands in the derived
        // column list and breaks this count, which is the point: it must fail the census loudly
        // rather than vanish into `instance header`. Filtering by visibility instead would pull the
        // four private residual fields in as columns AND swallow a later private field silently.
        assertThat(SnapshotColumnHeapWalker.COLUMN_NAMES).hasSize(28);
        assertThat(SnapshotColumnHeapWalker.COLUMN_NAMES).containsExactlyElementsOf(EXPECTED_COLUMNS);

        List<String> excluded = declared.stream()
                .filter(n -> !SnapshotColumnHeapWalker.COLUMN_NAMES.contains(n))
                .toList();
        assertThat(excluded).containsExactlyElementsOf(SnapshotColumnHeapWalker.RESIDUAL_FIELD_NAMES);

        // A rename on EITHER side fails: the four excluded field names must also be the first four
        // residual line-item names.
        assertThat(EXPECTED_RESIDUAL_LINE_ITEMS.subList(0, 4))
                .isEqualTo(SnapshotColumnHeapWalker.RESIDUAL_FIELD_NAMES);
        assertThat(declared).hasSize(32);
    }

    // ===========================================================================================
    // T009 — the SC-002 identity
    // ===========================================================================================

    @Test
    @DisplayName("T009 SC-002: Σ28 columns + Σ6 residual == a separate whole-instance walk, exactly")
    void perBucketTotalEqualsIndependentWholeInstanceWalk() {
        InMemoryGraphSnapshot snapshot = twoArtifactSnapshot();
        CensusRun run = SnapshotColumnHeapWalker.run(snapshot);

        assertThat(run.leftTotal()).isEqualTo(run.rightTotal());
        assertThat(run.identityHolds()).isTrue();
        // No tolerance is invented, and neither side may be zero-by-accident.
        assertThat(run.leftTotal()).isPositive();
        assertThat(run.census().columnTotal() + run.census().residualTotal())
                .isEqualTo(run.leftTotal());

        // The right side is genuinely re-derivable on its own: a bare second invocation of the
        // whole-instance walk, with no per-bucket walk in the picture at all, produces the same
        // total. (This is what makes `right` a measurement rather than an echo of `left`.)
        assertThat(SnapshotColumnHeapWalker.censusWholeInstance(snapshot).total())
                .isEqualTo(run.rightTotal());
    }

    // ===========================================================================================
    // T010 — droppedLinks-only Links
    // ===========================================================================================

    @Test
    @DisplayName("T010 US1 AC3: dropped-link bytes land on the droppedLinks residual line-item")
    void droppedLinkBytesLandOnTheDroppedLinksLineItemSpecifically() {
        String danglingReason = new String("dangling-reason-unique-to-the-dropped-capture");
        Link dangling = new Link("java.class:A|reads|db.table:Absent", "java.class:A",
                "db.table:Absent", "reads", Confidence.INFERRED, danglingReason, Map.of(),
                "producer-dropped", "gen-dropped",
                List.of(new Evidence("producer-dropped", "Mapper.xml", 42, 44, "select",
                        "reason-dropped", Confidence.INFERRED)));

        InMemoryGraphSnapshot snapshot = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-artifacts").graphGenerationId("gen-graph")
                .addArtifact(artifact("java.class:A", 0))
                .addArtifact(artifact("java.class:B", 1))
                .addLink(link("java.class:A", "java.class:B", 0))
                .addLink(dangling)
                .build();
        assertThat(snapshot.droppedLinks()).hasSize(1);

        CensusRun run = SnapshotColumnHeapWalker.run(snapshot);
        Census census = run.census();

        // The Link record pruned in Pass 2 is reachable from NO column. A fat feature-268 capture
        // must therefore be visible on its own named line-item — not folded into
        // `jvm-shared (excluded)` and not parked in an unnamed leftover.
        assertThat(census.ownerOf(snapshot.droppedLinks().get(0))).isEqualTo("droppedLinks");
        assertThat(census.ownerOf(danglingReason)).isEqualTo("droppedLinks");
        assertThat(census.lineItem("droppedLinks").exclusiveBytes())
                .isGreaterThan(SnapshotColumnHeapWalker.shallowSizeOf(snapshot.droppedLinks()));
        assertThat(run.identityHolds()).isTrue();
    }

    // ===========================================================================================
    // T011 — null Map[] / List[] slots and a null Evidence 8th component
    // ===========================================================================================

    @Test
    @DisplayName("T011: null Map[]/List[] slots and a null Evidence precision invent no retained object")
    void nullArraySlotsAndNullEvidencePrecisionAddNothing() {
        Evidence unstatedPrecision = new Evidence("producer-ev", "src/A.java", 1, 2, "snippet",
                "reason-ev", Confidence.EXACT); // seven-arg overload: precision stays null
        assertThat(unstatedPrecision.precision()).isNull();
        Evidence statedPrecision = new Evidence("producer-ev2", "src/B.java", 3, 4, "snippet2",
                "reason-ev2", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);

        Artifact a = new Artifact("java.class:A", "java.class", "mod-A", "name-A", "qname-A",
                "summary-A", "", "src/A.java", Map.of(), "producer-A", "gen-A",
                List.of(unstatedPrecision, statedPrecision));
        InMemoryGraphSnapshot snapshot = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-artifacts").graphGenerationId("gen-graph")
                .addArtifact(a)
                .build();

        // The Builder always assigns a.fields() / a.evidence() (InMemoryGraphSnapshot.java:136-139)
        // and Artifact.java:40-44 forbids null fields and empty evidence, so a null SLOT is not
        // Builder-emitted. Obtain it test-only: same package, and the arrays are mutable. No
        // production setter is added.
        snapshot.artifactFields[0] = null;
        snapshot.artifactEvidence[0] = null;

        CensusRun run = SnapshotColumnHeapWalker.run(snapshot);
        Census census = run.census();

        // Exactly the array objects, nothing below the null slots. A walker that fabricated size for
        // an absent referent would exceed these.
        assertThat(census.column("artifactFields").exclusiveBytes())
                .isEqualTo(SnapshotColumnHeapWalker.shallowSizeOf(snapshot.artifactFields));
        assertThat(census.column("artifactEvidence").exclusiveBytes())
                .isEqualTo(SnapshotColumnHeapWalker.shallowSizeOf(snapshot.artifactEvidence));
        assertThat(run.identityHolds()).isTrue();
    }

    /**
     * Final-review fold (Cursor diff gate, 2026-08-15). The test above nulls
     * {@code artifactEvidence[0]}, which makes BOTH {@code Evidence} instances unreachable — so it
     * pins the null-SLOT half of its name and leaves feature 338's nullable 8th component
     * completely unwalked. This test keeps the slot populated so the component is actually reached.
     *
     * <p>The oracle is exact rather than an inequality: a null {@code precision()} and a stated one
     * occupy the SAME reference field, so the two {@code Evidence} objects must have identical
     * shallow size, and the stated one's {@code EvidencePrecision} constant is an {@code Enum} —
     * FR-013 excludes it from column ownership, so it lands in {@code jvm-shared (excluded)} and
     * NOT in {@code artifactEvidence}. A walker that invented a retained object for the null
     * component, or that charged the enum constant to the column, fails here.
     */
    @Test
    @DisplayName("T011a: a null Evidence 8th component is walked and adds no retained object")
    void nullEvidencePrecisionIsWalkedAndAddsNoRetainedObject() {
        Evidence unstatedPrecision = new Evidence("producer-ev", "src/A.java", 1, 2, "snippet",
                "reason-ev", Confidence.EXACT); // seven-arg overload: precision stays null
        Evidence statedPrecision = new Evidence("producer-ev", "src/A.java", 1, 2, "snippet",
                "reason-ev", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
        assertThat(unstatedPrecision.precision()).isNull();
        assertThat(statedPrecision.precision()).isEqualTo(EvidencePrecision.EXACT_RANGE);

        // Identical field-by-field except the 8th component, so any size difference is that
        // component alone.
        assertThat(SnapshotColumnHeapWalker.shallowSizeOf(unstatedPrecision))
                .isEqualTo(SnapshotColumnHeapWalker.shallowSizeOf(statedPrecision));

        InMemoryGraphSnapshot withNull = singleArtifactCarrying(unstatedPrecision);
        InMemoryGraphSnapshot withStated = singleArtifactCarrying(statedPrecision);

        CensusRun nullRun = SnapshotColumnHeapWalker.run(withNull);
        CensusRun statedRun = SnapshotColumnHeapWalker.run(withStated);

        // The enum constant is FR-013-excluded, so the column bytes are equal either way: the
        // stated precision adds NOTHING to artifactEvidence.
        assertThat(nullRun.census().column("artifactEvidence").exclusiveBytes())
                .isEqualTo(statedRun.census().column("artifactEvidence").exclusiveBytes());

        // And it is genuinely reached, not skipped: the stated run charges one more excluded enum
        // than the null run.
        assertThat(statedRun.census().excludedCategoryCounts().get("enumCount"))
                .isGreaterThan(nullRun.census().excludedCategoryCounts().get("enumCount"));

        assertThat(nullRun.identityHolds()).isTrue();
        assertThat(statedRun.identityHolds()).isTrue();
    }

    private static InMemoryGraphSnapshot singleArtifactCarrying(Evidence evidence) {
        Artifact a = new Artifact("java.class:A", "java.class", "mod-A", "name-A", "qname-A",
                "summary-A", "", "src/A.java", Map.of(), "producer-A", "gen-A", List.of(evidence));
        return InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-artifacts").graphGenerationId("gen-graph")
                .addArtifact(a)
                .build();
    }

    /**
     * Final-review fold (fresh-Opus final review + Cursor diff gate, 2026-08-15) — a latent trap,
     * not a live defect.
     *
     * <p>{@code execute()} and {@code censusWholeInstance} push top-level roots from
     * {@code COLUMN_FIELDS} / {@code ALL_INSTANCE_FIELDS}, which filter only static and synthetic
     * fields — unlike {@code referentsOf}, which correctly skips primitives. Today every instance
     * field of {@code InMemoryGraphSnapshot} is a reference type, so nothing boxes. Add one
     * {@code int} field and {@code Field.get} would return a freshly boxed {@code Integer}: the
     * census would charge a phantom object with no heap existence, and because BOTH walks box
     * independently, {@code left == right} would still hold and SC-002 would not catch it.
     *
     * <p>This pins the precondition the walker silently relies on, so the trap surfaces as a named
     * failure on the commit that introduces it rather than as a quietly wrong byte figure.
     */
    @Test
    @DisplayName("InMemoryGraphSnapshot has no primitive instance field (the walker's unstated precondition)")
    void snapshotHasNoPrimitiveInstanceFieldSoNothingBoxesDuringTheWalk() {
        List<String> primitives = new ArrayList<>();
        for (Field f : InMemoryGraphSnapshot.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                continue;
            }
            if (f.getType().isPrimitive()) {
                primitives.add(f.getName() + " : " + f.getType().getName());
            }
        }
        assertThat(primitives)
                .as("A primitive instance field would be boxed by Field.get in execute() and "
                        + "censusWholeInstance, charging a phantom object to the census. Both walks "
                        + "would box independently, so SC-002 would still hold and nothing else "
                        + "would catch it. If this fails, teach those two roots to skip primitives "
                        + "the way referentsOf already does.")
                .isEmpty();
    }

    // ===========================================================================================
    // T012 — empty snapshot
    // ===========================================================================================

    @Test
    @DisplayName("T012: an empty snapshot still has exactly the six residual line-items and SC-002 holds")
    void emptySnapshotKeepsTheClosedResidualAndTheIdentity() {
        InMemoryGraphSnapshot snapshot = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("empty").graphGenerationId("empty")
                .build();
        assertThat(snapshot.artifactCount()).isZero();
        assertThat(snapshot.linkCount()).isZero();

        CensusRun run = SnapshotColumnHeapWalker.run(snapshot);
        Census census = run.census();

        assertThat(census.columns()).hasSize(28);
        assertThat(census.residualLineItems()).extracting(LineItem::name)
                .containsExactlyElementsOf(EXPECTED_RESIDUAL_LINE_ITEMS);
        assertThat(census.lineItem("instance header").exclusiveBytes())
                .isEqualTo(SnapshotColumnHeapWalker.shallowSizeOf(snapshot));
        assertThat(run.identityHolds()).isTrue();

        // MEASURED, not assumed: with no drops, `List.copyOf(emptyList)` returns the canonical
        // List.of() singleton, which is on FR-013's exclusion list. So an EMPTY capture lands on
        // `jvm-shared (excluded)` with an emptyListCount, and the droppedLinks line-item is 0 —
        // while a NON-empty capture lands on droppedLinks (T010). Both are the spec's rules; this
        // records the interaction rather than leaving a reader to guess which one wins.
        assertThat(snapshot.droppedLinks()).isSameAs(List.of());
        assertThat(census.lineItem("droppedLinks").exclusiveBytes()).isZero();
        assertThat(census.excludedCategoryCounts().get("emptyListCount")).isPositive();
    }

    // ===========================================================================================
    // T013 — the unmatched-object rule
    // ===========================================================================================

    @Test
    @DisplayName("T013 FR-005: a reachable object charged nowhere fails the run, named by class and identity hash")
    void reachableButUnchargedObjectFailsTheRunAndIsNamed() {
        String uniqueReason = new String("reason-that-only-linkReasons-retains");
        InMemoryGraphSnapshot snapshot = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-artifacts").graphGenerationId("gen-graph")
                .addArtifact(artifact("java.class:A", 0))
                .addArtifact(artifact("java.class:B", 1))
                .addLink(new Link("java.class:A|calls|java.class:B", "java.class:A", "java.class:B",
                        "calls", Confidence.EXACT, uniqueReason, Map.of(), "producer-link",
                        "gen-link", List.of(new Evidence("producer-link", "src/A.java", 7, 8,
                        "snippet-link", "reason-link-evidence", Confidence.EXACT))))
                .build();
        assertThat(snapshot.linkReasons[0]).isSameAs(uniqueReason);

        assertThatThrownBy(() -> SnapshotColumnHeapWalker.run(snapshot,
                Options.production().omitting("linkReasons")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("342 census defect (FR-005)")
                .hasMessageContaining("CLOSED enumeration")
                .hasMessageContaining(SnapshotColumnHeapWalker.describe(uniqueReason))
                .hasMessageContaining(SnapshotColumnHeapWalker.describe(snapshot.linkReasons));

        // And those bytes are NOT quietly absorbed: with the recording hook on (so the run returns
        // instead of throwing) every residual line-item is byte-identical to the clean run's.
        Census clean = SnapshotColumnHeapWalker.run(snapshot).census();
        Census omitted = SnapshotColumnHeapWalker.run(snapshot,
                Options.production().omitting("linkReasons").recordingUnmatched()).census();
        assertThat(omitted.residualLineItems()).isEqualTo(clean.residualLineItems());
        assertThat(omitted.unmatchedBytes()).isPositive();
    }

    // ===========================================================================================
    // T014 — SC-002 sabotage (a): double-charge a shared String => left > right
    // ===========================================================================================

    @Test
    @DisplayName("T014 SC-002 sabotage (a): charging one shared String to two columns makes left > right")
    void doubleChargingASharedStringMakesTheLeftSideExceedTheRight() throws Exception {
        String shared = new String("shared-between-artifactNames-and-artifactQualifiedNames");
        InMemoryGraphSnapshot snapshot = sharedNameSnapshot(shared);
        assertThat(snapshot.artifactNames[0]).isSameAs(snapshot.artifactQualifiedNames[0]);

        CensusRun clean = SnapshotColumnHeapWalker.run(snapshot);
        assertThat(clean.identityHolds()).isTrue();

        CensusRun sabotaged = SnapshotColumnHeapWalker.run(snapshot,
                Options.production().doubleCharging(shared));

        assertThat(sabotaged.leftTotal()).isGreaterThan(sabotaged.rightTotal());
        assertThat(sabotaged.rightTotal()).isEqualTo(clean.rightTotal());
        // Exactly the shared String's retained subgraph was counted twice — not "some more bytes".
        assertThat(sabotaged.leftTotal() - clean.leftTotal()).isEqualTo(retainedStringBytes(shared));
    }

    // ===========================================================================================
    // T015 / T016 — SC-002 sabotage (b): omit a column, two SEPARATE observables
    // ===========================================================================================

    @Test
    @DisplayName("T015 sabotage (b)(i): omitting a column throws, naming an object FROM that column")
    void omittingAColumnFailsLoudAndNamesAnObjectFromIt() {
        String uniqueSummary = new String("summary-retained-only-by-artifactSummaries");
        InMemoryGraphSnapshot snapshot = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-artifacts").graphGenerationId("gen-graph")
                .addArtifact(new Artifact("java.class:A", "java.class", "mod-A", "name-A", "qname-A",
                        uniqueSummary, "", "src/A.java", Map.of(), "producer-A", "gen-A",
                        List.of(new Evidence("producer-ev", "src/A.java", 1, 2, "snippet",
                                "reason-ev", Confidence.EXACT))))
                .build();
        assertThat(snapshot.artifactSummaries[0]).isSameAs(uniqueSummary);

        // A `visitList.size() == 28` check or a bare "it threw" assertion would satisfy this test
        // while the omitted objects were silently dropped — which is the complement residual the
        // spec already rejected, reappearing at task level. Asserting the IDENTITY of what the
        // failure names is what forces the walker to diff instance-reachable against charged.
        assertThatThrownBy(() -> SnapshotColumnHeapWalker.run(snapshot,
                Options.production().omitting("artifactSummaries")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(SnapshotColumnHeapWalker.describe(uniqueSummary))
                .hasMessageContaining(SnapshotColumnHeapWalker.describe(snapshot.artifactSummaries));
    }

    @Test
    @DisplayName("T016 sabotage (b)(ii): with unmatched merely recorded, left < right and left + unmatched == right")
    void omittingAColumnMakesTheLeftSideFallShortByExactlyTheUnmatchedBytes() {
        String uniqueSummary = new String("summary-retained-only-by-artifactSummaries-2");
        InMemoryGraphSnapshot snapshot = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-artifacts").graphGenerationId("gen-graph")
                .addArtifact(new Artifact("java.class:A", "java.class", "mod-A", "name-A", "qname-A",
                        uniqueSummary, "", "src/A.java", Map.of(), "producer-A", "gen-A",
                        List.of(new Evidence("producer-ev", "src/A.java", 1, 2, "snippet",
                                "reason-ev", Confidence.EXACT))))
                .build();

        CensusRun sabotaged = SnapshotColumnHeapWalker.run(snapshot,
                Options.production().omitting("artifactSummaries").recordingUnmatched());
        Census census = sabotaged.census();

        assertThat(sabotaged.leftTotal()).isLessThan(sabotaged.rightTotal());
        assertThat(sabotaged.leftTotal() + census.unmatchedBytes()).isEqualTo(sabotaged.rightTotal());
        assertThat(census.unmatchedCount()).isPositive();

        // Residual stays CLOSED: the omitted objects were not reclassified into it. This is the
        // false green contracts/census-table.md names — a set-complement residual would pass the
        // fail-loud half and silently keep left == right here.
        assertThat(census.residualLineItems()).extracting(LineItem::name)
                .containsExactlyElementsOf(EXPECTED_RESIDUAL_LINE_ITEMS);
        Census clean = SnapshotColumnHeapWalker.run(snapshot).census();
        assertThat(census.residualLineItems()).isEqualTo(clean.residualLineItems());
        assertThat(census.column("artifactSummaries").exclusiveBytes()).isZero();
    }

    // ===========================================================================================
    // T018 / T019 — exclusive bytes, not cardinality, not shallow size
    // ===========================================================================================

    @Test
    @DisplayName("T018 US2 AC1: a shared String's exclusiveBytes go to the EARLIER column only")
    void sharedStringExclusiveBytesGoToTheEarlierColumn() throws Exception {
        String shared = new String("shared-string-payload-for-first-visit-ownership");
        InMemoryGraphSnapshot snapshot = sharedNameSnapshot(shared);
        Census census = SnapshotColumnHeapWalker.run(snapshot).census();

        // artifactNames (:72) is declared before artifactQualifiedNames (:73).
        assertThat(census.ownerOf(shared)).isEqualTo("artifactNames");

        // The EARLIER column's bytes include the String AND its payload byte[] — asserting only
        // N/D/C (or D < N) would accept a walker that never descends into String payloads, which
        // would leave the dictionary bet unreadable and this whole feature vacuous.
        assertThat(census.column("artifactNames").exclusiveBytes()).isEqualTo(
                SnapshotColumnHeapWalker.shallowSizeOf(snapshot.artifactNames)
                        + retainedStringBytes(shared));

        // The LATER column's bytes exclude that retained size entirely: its only element is the
        // already-owned instance, so what is left is the array object alone.
        assertThat(census.column("artifactQualifiedNames").exclusiveBytes())
                .isEqualTo(SnapshotColumnHeapWalker.shallowSizeOf(snapshot.artifactQualifiedNames));

        // FR-004 / US2 AC3: an ordinary shared String is charged in full to the first visiting
        // column and is NOT diverted to residual on any "might be interned" grounds.
        assertThat(census.residualLineItems()).extracting(LineItem::name)
                .containsExactlyElementsOf(EXPECTED_RESIDUAL_LINE_ITEMS);
        assertThat(census.ownerOf(shared)).isNotIn(EXPECTED_RESIDUAL_LINE_ITEMS);
    }

    @Test
    @DisplayName("T019: a String[] with a unique payload costs strictly more than the array's shallow size")
    void stringArrayColumnExceedsItsOwnShallowSize() throws Exception {
        String uniqueSummary = new String("a-summary-long-enough-that-its-payload-is-not-free");
        InMemoryGraphSnapshot snapshot = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-artifacts").graphGenerationId("gen-graph")
                .addArtifact(new Artifact("java.class:A", "java.class", "mod-A", "name-A", "qname-A",
                        uniqueSummary, "", "src/A.java", Map.of(), "producer-A", "gen-A",
                        List.of(new Evidence("producer-ev", "src/A.java", 1, 2, "snippet",
                                "reason-ev", Confidence.EXACT))))
                .build();
        Census census = SnapshotColumnHeapWalker.run(snapshot).census();

        long shallow = SnapshotColumnHeapWalker.shallowSizeOf(snapshot.artifactSummaries);
        // A shallow-only walker reporting array headers as "the column's heap cost" fails here.
        assertThat(census.column("artifactSummaries").exclusiveBytes()).isGreaterThan(shallow);

        // MEASURED WEAKNESS, then closed. A temporary sabotage that stopped the walk descending
        // into String payloads left the assertion above still passing — array + String header is
        // already "strictly greater" — so the strict inequality alone does NOT pin the payload.
        // T018 did catch that sabotage, which is the contract's division of labour; this exact
        // oracle closes the gap here too rather than leaving a reader to rely on the other test.
        assertThat(census.column("artifactSummaries").exclusiveBytes())
                .isEqualTo(shallow + retainedStringBytes(uniqueSummary));
    }

    // ===========================================================================================
    // T020 / T024a — FR-006 N / D / C
    // ===========================================================================================

    @Test
    @DisplayName("T020 FR-006: N, D and C are separate integers on the 14 String[] columns, and only those")
    void cardinalityIsReportedAsSeparateIntegersOnStringArrayColumnsOnly() {
        String repeated = new String("repeated-name-instance");
        String equalButDistinct = new String(repeated.toCharArray()); // equal content, new identity
        assertThat(equalButDistinct).isEqualTo(repeated).isNotSameAs(repeated);

        InMemoryGraphSnapshot snapshot = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-artifacts").graphGenerationId("gen-graph")
                .addArtifact(namedArtifact("java.class:A", repeated))
                .addArtifact(namedArtifact("java.class:B", repeated))
                .addArtifact(namedArtifact("java.class:C", equalButDistinct))
                .build();
        Census census = SnapshotColumnHeapWalker.run(snapshot).census();

        // N = 3 slots, D = 2 identity-distinct referents, C = 1 content-distinct value.
        // C < D shows duplicate content behind distinct instances; D < N shows sharing. Neither is
        // a byte figure and neither may stand in for one.
        Cardinality names = census.column("artifactNames").cardinality();
        assertThat(names).isEqualTo(new Cardinality(3, 2, 1));
        assertThat(names.c()).isLessThanOrEqualTo(names.d());
        assertThat(names.d()).isLessThanOrEqualTo(names.n());
        assertThat(census.column("artifactNames").exclusiveBytes()).isNotEqualTo(names.n());

        // Exactly the 14 String[] columns carry N/D/C; every other column omits it — including
        // linkConfidences (Confidence[]), where a cardinality triple would invite the reader to
        // read enum sharing as string sharing.
        List<String> withCardinality = census.columns().stream()
                .filter(r -> r.cardinality() != null).map(ColumnRow::name).toList();
        assertThat(withCardinality).containsExactlyElementsOf(STRING_ARRAY_COLUMNS);
        assertThat(census.column("linkConfidences").cardinality()).isNull();
        assertThat(census.column("forwardOffsets").cardinality()).isNull();
        assertThat(census.column("artifactFields").cardinality()).isNull();
        assertThat(census.column("idToHandle").cardinality()).isNull();

        // Nulls count toward N but toward neither D nor C.
        assertThat(SnapshotColumnHeapWalker.cardinalityOf(new String[] {repeated, null, null}))
                .isEqualTo(new Cardinality(3, 1, 1));
    }

    // ===========================================================================================
    // T021 / T022 / T024 — FR-013, the closed exclusion list
    // ===========================================================================================

    @Test
    @DisplayName("T021: linkConfidences costs the array object alone; the enum constants are jvm-shared")
    void confidenceArrayColumnIsTheArrayObjectAlone() {
        InMemoryGraphSnapshot snapshot = twoArtifactSnapshot();
        assertThat(snapshot.linkConfidences).isNotEmpty();

        Census census = SnapshotColumnHeapWalker.run(snapshot).census();

        assertThat(census.column("linkConfidences").exclusiveBytes())
                .isEqualTo(SnapshotColumnHeapWalker.shallowSizeOf(snapshot.linkConfidences));
        assertThat(census.ownerOf(Confidence.EXACT)).isEqualTo("jvm-shared (excluded)");
        assertThat(census.excludedCategoryCounts().get("enumCount")).isPositive();
        // The cut is charge-and-descend, not skip: an enum's `name` String is charged to
        // jvm-shared too. Implemented as a skip it would be reachable-but-unmatched and FR-005
        // would fail every snapshot that carries linkConfidences.
        assertThat(census.ownerOf(Confidence.EXACT.name())).isEqualTo("jvm-shared (excluded)");
        assertThat(census.lineItem("jvm-shared (excluded)").exclusiveBytes())
                .isGreaterThan(SnapshotColumnHeapWalker.shallowSizeOf(Confidence.EXACT));
    }

    @Test
    @DisplayName("T022: the canonical empty-collection identities hold on THIS JVM (asserted, not assumed)")
    void canonicalEmptyCollectionIdentitiesHoldOnThisJvm() {
        // FR-013 rule 3 is an identity check (`o == Map.of()`). If these identities were false on
        // temurin-25, empty maps would miss the exclusion list and would have to fail-loud as
        // unmatched rather than land on artifactFields. Do not assume it — assert it.
        assertThat(Map.copyOf(Map.of())).isSameAs(Map.of());
        assertThat(List.copyOf(List.of())).isSameAs(List.of());
        assertThat(Set.copyOf(Set.of())).isSameAs(Set.of());
        assertThat(List.copyOf(new ArrayList<>())).isSameAs(List.of());
        assertThat(Map.of()).isSameAs(Map.of());
        assertThat(List.of()).isSameAs(List.of());
        assertThat(Set.of()).isSameAs(Set.of());

        // And the production path really does produce that singleton (Artifact.java:40).
        Artifact a = artifact("java.class:A", 0);
        assertThat(a.fields()).isSameAs(Map.of());
    }

    @Test
    @DisplayName("T024 FR-013: excluded objects go to jvm-shared with per-category counts and to no column")
    void closedExclusionListIsChargedToJvmSharedAndNeverToAColumn() {
        InMemoryGraphSnapshot snapshot = twoArtifactSnapshot();
        Census census = SnapshotColumnHeapWalker.run(snapshot).census();

        assertThat(census.ownerOf(Map.of())).isEqualTo("jvm-shared (excluded)");
        assertThat(census.ownerOf(Confidence.EXACT)).isEqualTo("jvm-shared (excluded)");
        assertThat(census.excludedCategoryCounts())
                .containsOnlyKeys("enumCount", "classCount", "emptyListCount", "emptyMapCount",
                        "emptySetCount");
        assertThat(census.excludedCategoryCounts().get("enumCount")).isPositive();
        assertThat(census.excludedCategoryCounts().get("emptyMapCount")).isPositive();

        // artifactFields (:77) is declared before linkFields (:92); neither owns the empty-map
        // singleton. An earlier spec draft charged it to artifactFields; that is superseded.
        assertThat(census.ownerOf(Map.of())).isNotEqualTo("artifactFields");
        assertThat(census.ownerOf(Map.of())).isNotEqualTo("linkFields");

        // An ordinary String is NOT on the exclusion list: charged in full to its first visiting
        // column, never diverted to residual (FR-004 / US2 AC3).
        assertThat(census.ownerOf(snapshot.idTable[0])).isEqualTo("idTable");
    }

    // ===========================================================================================
    // T023 — first-visit sharing of constructor-assigned ids
    // ===========================================================================================

    @Test
    @DisplayName("T023: constructor-shared ids charge to idTable; idToHandle keeps map structure and boxed handles")
    void constructorSharedIdsChargeToIdTableNotIdToHandle() {
        InMemoryGraphSnapshot snapshot = twoArtifactSnapshot();
        Census census = SnapshotColumnHeapWalker.run(snapshot).census();

        // idToHandle.putIfAbsent(id, h) then idTable[h] = id (InMemoryGraphSnapshot.java:125-129):
        // the SAME String instance is in both, and idTable (:55) is declared before idToHandle (:56).
        String id0 = snapshot.idTable[0];
        assertThat(snapshot.idToHandle.keySet().stream().anyMatch(k -> k == id0)).isTrue();
        assertThat(census.ownerOf(id0)).isEqualTo("idTable");

        // idToHandle's exclusive remainder is map structure plus the boxed Integer handles — which
        // is why a small idToHandle byte figure means "its keys were already charged to idTable",
        // not "the map is cheap".
        Integer boxedHandle = snapshot.idToHandle.get(id0);
        assertThat(census.ownerOf(boxedHandle)).isEqualTo("idToHandle");
        assertThat(census.column("idToHandle").exclusiveBytes())
                .isGreaterThan(SnapshotColumnHeapWalker.shallowSizeOf(snapshot.idToHandle));
        assertThat(census.column("idTable").exclusiveBytes()).isGreaterThan(
                SnapshotColumnHeapWalker.shallowSizeOf(snapshot.idTable));
    }

    // ===========================================================================================
    // Fixtures
    // ===========================================================================================

    private static InMemoryGraphSnapshot twoArtifactSnapshot() {
        return InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-artifacts").graphGenerationId("gen-graph")
                .addArtifact(artifact("java.class:A", 0))
                .addArtifact(artifact("java.class:B", 1))
                .addLink(link("java.class:A", "java.class:B", 0))
                .build();
    }

    /** Two {@code String[]} columns holding the SAME instance, plus per-column unique strings. */
    private static InMemoryGraphSnapshot sharedNameSnapshot(String shared) {
        return InMemoryGraphSnapshot.builder()
                .artifactGenerationId("gen-artifacts").graphGenerationId("gen-graph")
                .addArtifact(new Artifact("java.class:A", "java.class", "mod-A", shared, shared,
                        "summary-A-unique", "", "src/A.java", Map.of(), "producer-A", "gen-A",
                        List.of(new Evidence("producer-ev", "src/A.java", 1, 2, "snippet-A",
                                "reason-ev-A", Confidence.EXACT))))
                .build();
    }

    private static Artifact artifact(String id, int i) {
        return new Artifact(id, "java.class", "mod-" + i, "name-" + i, "qname-" + i,
                "summary-" + i, "", "src/File" + i + ".java", Map.of(), "producer-" + i,
                "gen-artifact-" + i,
                List.of(new Evidence("producer-ev-" + i, "src/File" + i + ".java", 1, 2,
                        "snippet-" + i, "reason-ev-" + i, Confidence.EXACT)));
    }

    private static Artifact namedArtifact(String id, String name) {
        return new Artifact(id, "java.class", "mod-" + id, name, "qname-" + id, "summary-" + id,
                "", "src/" + id + ".java", Map.of(), "producer-" + id, "gen-" + id,
                List.of(new Evidence("producer-ev-" + id, "src/" + id + ".java", 1, 2,
                        "snippet-" + id, "reason-ev-" + id, Confidence.EXACT)));
    }

    private static Link link(String source, String target, int i) {
        return new Link(source + "|calls|" + target, source, target, "calls", Confidence.EXACT,
                "reason-link-" + i, Map.of(), "producer-link-" + i, "gen-link-" + i,
                List.of(new Evidence("producer-link-ev-" + i, "src/File" + i + ".java", 5, 6,
                        "snippet-link-" + i, "reason-link-ev-" + i, Confidence.EXACT)));
    }

    /**
     * The String object plus its payload {@code byte[]} — the retained subgraph of a String that no
     * other reachable object shares. Read through {@code java.lang.String.value}, which the module
     * argLine opens.
     */
    private static long retainedStringBytes(String s) throws Exception {
        Field value = String.class.getDeclaredField("value");
        value.setAccessible(true);
        byte[] payload = (byte[]) value.get(s);
        return SnapshotColumnHeapWalker.shallowSizeOf(s) + SnapshotColumnHeapWalker.shallowSizeOf(payload);
    }

}
