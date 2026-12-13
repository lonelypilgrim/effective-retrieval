package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (T010 / FR-041 / SC-004) — byte-identical determinism. Serializing the SAME packet twice over
 * the SAME in-memory snapshot yields {@code Arrays.equals} bytes (the 173 lesson — REAL byte compare, NOT
 * record equality). Evidence-ref ids are stable {@code ev-<n>}; ordering is canonical.
 */
class RelatedContextDeterminismTest {

    private static final String GEN = "gen-det";

    private static Artifact a(String id, String kind) {
        Evidence ev = new Evidence("java-source", "src/" + id.hashCode() + ".java", 1, 4, "code",
                "declaration", Confidence.EXACT);
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, id, "summary", "patient save loadFoo", "src/x.java",
                Map.of(), "java-source", GEN, List.of(ev));
    }

    private GraphSnapshot snapshot() {
        String m = "java.method:com.x.Svc#savePatient()";
        String c = "java.class:com.x.Svc";
        String t = "db.table:patient";
        List<Artifact> arts = List.of(a(m, "java.method"), a(c, "java.class"), a(t, "db.table"));
        List<Link> links = new ArrayList<>(List.of(
                new Link("l1", c, m, "declares", Confidence.EXACT, "declares", Map.of(), "java-source", GEN,
                        List.of(new Evidence("java-source", "src/Svc.java", 1, 2, "d", "declares", Confidence.EXACT))),
                new Link("l2", m, t, "writes", Confidence.INFERRED, "writes", Map.of(), "java-source", GEN,
                        List.of(new Evidence("java-source", "src/Svc.java", 3, 4, "w", "writes", Confidence.INFERRED)))));
        return new GraphSnapshotStore().build(GEN, GEN, arts, links);
    }

    private RelatedContextResponse assemble() {
        GraphSnapshot s = snapshot();
        String m = "java.method:com.x.Svc#savePatient()";
        RelatedContextAssembler.SearchPort search =
                (q, max, kinds) -> RelatedContextAssembler.SeedSearchHits.passThrough(
                        List.of(RankedResult.exact(m, m, 1)));
        RelatedContextAssembler assembler = new RelatedContextAssembler(search, s, null,
                new RelatedExpansionPolicy(), GEN, "index:" + GEN + ":" + GEN, "FRESH");
        return assembler.assemble(RelatedContextRequest.builder("understand patient save").build());
    }

    @Test
    void twoAssembliesSerializeToIdenticalBytes() {
        byte[] first = ResponseJson.toJson(assemble()).getBytes(StandardCharsets.UTF_8);
        byte[] second = ResponseJson.toJson(assemble()).getBytes(StandardCharsets.UTF_8);
        assertThat(java.util.Arrays.equals(first, second)).as("byte-identical packets").isTrue();
    }

    @Test
    void evidenceRefIdsAreStableFirstEncounterOrder() {
        RelatedContextResponse r = assemble();
        assertThat(r.evidencePacket()).isNotEmpty();
        assertThat(r.evidencePacket().get(0).id()).isEqualTo("ev-1");
        // ids are sequential.
        for (int i = 0; i < r.evidencePacket().size(); i++) {
            assertThat(r.evidencePacket().get(i).id()).isEqualTo("ev-" + (i + 1));
        }
    }

    @Test
    void rankedResourceOrderIsStableAcrossRuns() {
        List<String> firstOrder = assemble().rankedResources().stream().map(RankedResource::artifactId).toList();
        List<String> secondOrder = assemble().rankedResources().stream().map(RankedResource::artifactId).toList();
        assertThat(firstOrder).isEqualTo(secondOrder);
        // the seed is always first.
        assertThat(firstOrder.get(0)).isEqualTo("java.method:com.x.Svc#savePatient()");
    }
}
