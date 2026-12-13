package io.effective.retrieval.core.runtime.explain;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 182 (T009 / R1) — re-deriving a hop's merged {@link Link} from
 * {@code snapshot.linksFrom(source)} filtered by {@code (type, target)} returns EXACTLY one merged Link
 * (the {@code sourceId|type|targetId} dedup key guarantees uniqueness), and ALL its merged Evidence
 * entries intern into DISTINCT {@code ev-<n>} refs.
 */
class HopLinkRederivationTest {

    private static final String GEN = "gen-rederive";

    @Test
    void multipleRawEvidencesMergeToOneLinkAndAllEvidencesIntern() {
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        // Two raw links with the SAME (source, type, target) but DIFFERENT evidence — merged on load.
        Link l1 = new Link("l1", a.id(), b.id(), "calls", Confidence.EXACT, "calls 1", Map.of(),
                "java-source", GEN, List.of(new Evidence("java-source", "src/A.java", 10, 10, "", "call site 1",
                        Confidence.EXACT)));
        Link l2 = new Link("l2", a.id(), b.id(), "calls", Confidence.INFERRED, "calls 2", Map.of(),
                "java-source", GEN, List.of(new Evidence("java-source", "src/A.java", 20, 20, "", "call site 2",
                        Confidence.EXACT)));
        GraphSnapshot snapshot = new GraphSnapshotStore().build(GEN, GEN, List.of(a, b), List.of(l1, l2));

        Link merged = ExplainRelatedFormatter.uniqueHopLink(snapshot, a.id(), "calls", b.id());

        assertThat(merged).isNotNull();
        assertThat(merged.sourceId()).isEqualTo(a.id());
        assertThat(merged.type()).isEqualTo("calls");
        assertThat(merged.targetId()).isEqualTo(b.id());
        // Link.merge picks the strongest confidence (EXACT > INFERRED) and concatenates all evidence.
        assertThat(merged.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(merged.evidence()).hasSize(2);

        io.effective.retrieval.core.runtime.context.EvidenceRefTable table =
                new io.effective.retrieval.core.runtime.context.EvidenceRefTable(false);
        List<String> refs = merged.evidence().stream().map(ev -> table.intern(a.id(), ev)).toList();
        assertThat(refs).containsExactly("ev-1", "ev-2");
        List<EvidenceRecord> records = table.records();
        assertThat(records).hasSize(2);
        assertThat(records).extracting(EvidenceRecord::lineStart).containsExactly(10, 20);
    }

    @Test
    void returnsNullWhenNoMatchingHopLinkOnPinnedSnapshot() {
        Artifact a = artifact("a:1");
        Artifact b = artifact("a:2");
        GraphSnapshot snapshot = new GraphSnapshotStore().build(GEN, GEN, List.of(a, b),
                List.of(new Link("l1", a.id(), b.id(), "calls", Confidence.EXACT, "calls", Map.of(),
                        "java-source", GEN, List.of(new Evidence("java-source", "src/A.java", 1, 1, "", "x",
                                Confidence.EXACT)))));
        assertThat(ExplainRelatedFormatter.uniqueHopLink(snapshot, a.id(), "writes", b.id())).isNull();
    }

    private static Artifact artifact(String id) {
        return new Artifact(id, id.substring(0, id.indexOf(':')), "module", id, id, "summary " + id,
                "search " + id, "src/" + id + ".java", Map.of(), "java-source", GEN,
                List.of(new Evidence("java-source", "src/" + id + ".java", 1, 1, "", "fixture", Confidence.EXACT)));
    }
}
