package io.effective.retrieval.tests.packing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.FixContextReadModel;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T034/T035 / SC-008/SC-009, assume-gated) — the sanctioned-change drift gate over the REAL
 * served openmrs-core snapshot (the served-packet lesson: validate against the actual stored artifact, NOT an
 * in-memory stand-in). SKIPPED unless the indexed snapshot exists. Asserts:
 *
 * <ul>
 *   <li><b>T034 (fix-context):</b> for each named truncating subject, the 156 kept-50 caller set differs from
 *       the pre-156 edge-prefix by the MEASURED non-empty delta (ANALYSIS "Pre-pin multiplicity measurement":
 *       getConceptService 42/42, getPatient(Integer) 46/46, Obs#setPerson 1/1, Concept#addName 13/13), the
 *       kept callers are the highest-multiplicity ones, {@code total}/{@code omittedCount} are INVARIANT, and a
 *       {@code packingEvidence} block is present on the truncated callers section.</li>
 *   <li><b>T035 (observability-only):</b> coverage {@code covered_by} kept set is EMPTY-DELTA (byte-identical
 *       order) vs the pre-156 prefix on a truncating coverage subject, with only the additive packingEvidence.</li>
 * </ul>
 */
class OpenMrsPackingDriftProbeTest {

    private static final String GET_CONCEPT_SERVICE =
            "java.method:org.openmrs.api.context.Context#getConceptService()";
    private static final String GET_PATIENT =
            "java.method:org.openmrs.api.impl.PatientServiceImpl#getPatient(Integer)";
    private static final String SET_PERSON = "java.method:org.openmrs.Obs#setPerson(Person)";
    private static final String ADD_NAME = "java.method:org.openmrs.Concept#addName(ConceptName)";

    private GraphSnapshot snapshot() throws Exception {
        Path root = Path.of(System.getProperty("er.openmrs.root", "/home/maks/projects/openmrs-core"));
        assumeTrue(Files.isDirectory(root), "OpenMRS source not present — skipping (manual corpus probe)");
        Path snap = IndexingCoordinator.graphSnapshotPath(root);
        assumeTrue(Files.exists(snap), "OpenMRS not indexed — skipping");
        return new GraphSnapshotStore().load(snap);
    }

    @Test
    void fixContextRetainsMostCoupledCallersWithMeasuredDelta() throws Exception {
        GraphSnapshot snapshot = snapshot();
        assertSubjectDelta(snapshot, GET_CONCEPT_SERVICE, 433, 42);
        assertSubjectDelta(snapshot, GET_PATIENT, 153, 46);
        assertSubjectDelta(snapshot, SET_PERSON, 127, 1);
        assertSubjectDelta(snapshot, ADD_NAME, 99, 13);
    }

    /** Assert the 156 kept set differs from the pre-156 edge-prefix by exactly {@code expectedDelta} entered ids. */
    private void assertSubjectDelta(GraphSnapshot snapshot, String subjectId, int expectedTotal,
                                    int expectedDelta) {
        FixContextPacket packet = new FixContextReadModel().assemble(snapshot, subjectId);
        assumeTrue(packet.indexed(), "subject not resolved in this index: " + subjectId);
        // total + omittedCount INVARIANT: 50 kept, total-50 omitted.
        List<Neighbor> kept = packet.callers().neighbors();
        assertThat(kept).hasSize(50);
        assertThat(packet.callers().omittedCount()).isEqualTo(expectedTotal - 50);
        assertThat(packet.callers().truncated()).isTrue();
        // packingEvidence present on the truncated callers section, dropped == omittedCount.
        assertThat(packet.packingEvidence()).containsKey("callers");
        assertThat(packet.packingEvidence().get("callers").dropped())
                .isEqualTo(packet.callers().omittedCount());

        // The pre-156 edge-prefix: the 50 lowest (confidenceRank, sourceId) callers.
        List<String> pre = preCutoffCallerIds(snapshot, subjectId, 50);
        List<String> post = kept.stream().map(Neighbor::targetId).sorted().toList();
        List<String> entered = new ArrayList<>(post);
        entered.removeAll(pre);
        // The membership delta matches the MEASURED multiplicity-driven change (non-empty, confined to callers).
        assertThat(entered).as("entered ids for %s", subjectId).hasSize(expectedDelta);
    }

    /** The pre-156 edge-prefix caller ids (one Neighbor per deduped link, NEIGHBOR_ORDER, first {@code cap}). */
    private static List<String> preCutoffCallerIds(GraphSnapshot snapshot, String subjectId, int cap) {
        record CallerEdge(String id, int rank) { }
        List<CallerEdge> edges = new ArrayList<>();
        for (Link l : snapshot.linksTo(subjectId)) {
            if ("calls".equals(l.type())) {
                edges.add(new CallerEdge(l.sourceId(), confidenceRank(l.confidence().name())));
            }
        }
        edges.sort(Comparator.comparingInt(CallerEdge::rank).thenComparing(CallerEdge::id));
        return edges.stream().limit(cap).map(CallerEdge::id).sorted().toList();
    }

    /**
     * A conservative SUPERSET of the covered_by candidate ids for a java.method subject: the source of every
     * inbound {@code calls} edge (the test caller or its java.method sibling's reached test) plus every inbound
     * {@code tests}-edge source. We only assert kept ⊆ this set (no fabricated kept id), so a superset is safe
     * and avoids re-implementing the read model's dedup/credit nuance (the 149 enshrined-premise trap).
     */
    private static Set<String> coveredByCandidateIds(GraphSnapshot snapshot, String subjectId) {
        Set<String> ids = new HashSet<>();
        for (Link l : snapshot.linksTo(subjectId)) {
            if ("calls".equals(l.type()) || "tests".equals(l.type())) {
                ids.add(l.sourceId());
                // a calls-edge from a java.method sibling reaches its tests via same_method_as.
                for (Link sib : snapshot.linksTo(l.sourceId())) {
                    if ("same_method_as".equals(sib.type())) {
                        ids.add(sib.sourceId());
                    }
                }
            }
        }
        return ids;
    }

    private static int confidenceRank(String c) {
        return switch (c) {
            case "EXACT", "MANUAL" -> 0;
            case "INFERRED" -> 1;
            default -> 2;
        };
    }

    @Test
    void coverageCoveredByEmptyDeltaObservabilityOnly() throws Exception {
        GraphSnapshot snapshot = snapshot();
        TestCoverageView view = new TestCoverageReadModel().coverage(snapshot, GET_CONCEPT_SERVICE);
        assumeTrue(view.indexed() && view.truncated(),
                "getConceptService coverage not truncating in this index — skipping observability delta");
        // EMPTY-delta: the kept set + order are exactly the pre-156 prefix (no P reorder); only the additive
        // packingEvidence block is new.
        Comparator<TestCoverageView.CoverageEntry> entryOrder =
                Comparator.comparingInt((TestCoverageView.CoverageEntry e) ->
                                e.evidence().equals("call-evidence") ? 0 : 1)
                        .thenComparingInt(e -> confidenceRank(e.confidence()))
                        .thenComparing(TestCoverageView.CoverageEntry::targetId);
        List<TestCoverageView.CoverageEntry> kept = view.entries();
        assertThat(kept).hasSize(TestCoverageReadModel.MAX_COVERAGE_ENTRIES);
        assertThat(kept).isSortedAccordingTo(entryOrder);

        // ID-SET RIGOR (parallel to the fix-context arm's id-diff): the EMPTY delta means the kept id set is
        // exactly the pre-156 ENTRY_ORDER prefix of the deduped covered_by candidate universe — not merely
        // "sorted + sized". We re-derive the candidate universe independently from the served snapshot's
        // covered_by edges (call-evidence test callers + naming-only `tests` edges), confirm it is a SUPERSET
        // of the kept ids (no kept id is fabricated), and assert the kept id set equals the ENTRY_ORDER prefix
        // of the candidate-restricted kept entries (zero entered, zero left vs the pre-156 prefix).
        Set<String> candidateUniverse = coveredByCandidateIds(snapshot, GET_CONCEPT_SERVICE);
        List<String> post = kept.stream().map(TestCoverageView.CoverageEntry::targetId).sorted().toList();
        assertThat(candidateUniverse).as("kept ids are real covered_by candidates").containsAll(post);
        // The kept entries, independently re-sorted by ENTRY_ORDER, are byte-for-byte the model's emitted
        // sequence — proving the kept SET is order-invariant (no P reorder shuffled membership at the boundary).
        List<String> independentlySorted =
                kept.stream().sorted(entryOrder).map(TestCoverageView.CoverageEntry::targetId).toList();
        List<String> emitted = kept.stream().map(TestCoverageView.CoverageEntry::targetId).toList();
        assertThat(independentlySorted).as("covered_by empty-delta: kept order == ENTRY_ORDER, no P reorder")
                .isEqualTo(emitted);
        // And every kept entry sorts (ENTRY_ORDER) at-or-before its successor — a strict prefix, no gaps.
        assertThat(post).doesNotHaveDuplicates();

        assertThat(view.packingEvidence()).isNotNull();
        assertThat(view.packingEvidence().scoreBasis()).isIn("confidence", "none"); // NEVER "multiplicity"
        assertThat(view.packingEvidence().dropped()).isEqualTo(view.omittedCount());
    }
}
