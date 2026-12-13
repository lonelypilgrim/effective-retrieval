package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T033 / FR-010) — packing selection is a PURE function of (multiplicity, confidence, role) + the
 * existing key: the SAME snapshot built with SHUFFLED artifact/link insertion order yields an {@code equals}
 * {@link FixContextPacket}; a double run is byte-identical; the selection is NOT insertion-order dependent.
 */
class PackingDeterminismTest {

    private final FixContextReadModel model = new FixContextReadModel();
    private static final String SUBJECT = "java.method:com.example.Hub#busy()";
    private static final Evidence EV =
            new Evidence("test", "X.java", 1, 2, "x", "x", Confidence.INFERRED);

    private static Artifact method(String id) {
        return new Artifact(id, "java.method", "root", id, id, id, id, "src/X.java", Map.of(), "test",
                "gen", List.of(EV));
    }

    /** A caller→subject link with {@code sites} call-site evidence elements (multiplicity). */
    private static List<Link> callsAt(String caller, int sites) {
        List<Link> out = new ArrayList<>();
        List<Evidence> ev = new ArrayList<>();
        for (int s = 0; s < sites; s++) {
            ev.add(new Evidence("test", "X.java", s + 1, s + 1, "x", "x", Confidence.INFERRED));
        }
        out.add(new Link("calls:" + caller + "->" + SUBJECT, caller, SUBJECT, "calls", Confidence.INFERRED,
                "calls", Map.of("resolutionStrategy", "exact-member"), "test", "gen", ev));
        return out;
    }

    private static GraphSnapshot build(long shuffleSeed) {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        artifacts.add(method(SUBJECT));
        for (int i = 0; i < 70; i++) {
            String caller = String.format("java.method:com.example.C%03d#x()", i);
            artifacts.add(method(caller));
            links.addAll(callsAt(caller, (i % 7) + 1)); // varied multiplicity 1..7
        }
        if (shuffleSeed != 0) {
            Collections.shuffle(artifacts, new java.util.Random(shuffleSeed));
            Collections.shuffle(links, new java.util.Random(shuffleSeed * 31));
        }
        return new GraphSnapshotStore().build("gen", "gen", artifacts, links);
    }

    @Test
    void shuffledInsertionOrderYieldsEqualPacket() {
        FixContextPacket a = model.assemble(build(0), SUBJECT);
        FixContextPacket b = model.assemble(build(12345), SUBJECT);
        FixContextPacket c = model.assemble(build(98765), SUBJECT);
        assertThat(a).isEqualTo(b);
        assertThat(b).isEqualTo(c);
        // truncation actually fired (70 callers > cap 50) and the packingEvidence is identical too.
        assertThat(a.callers().truncated()).isTrue();
        assertThat(a.packingEvidence()).isEqualTo(b.packingEvidence());
    }

    @Test
    void doubleRunByteIdentical() {
        GraphSnapshot snapshot = build(555);
        String first = serialize(model.assemble(snapshot, SUBJECT));
        String second = serialize(model.assemble(snapshot, SUBJECT));
        assertThat(first).isEqualTo(second);
    }

    @Test
    void selectionIsAPureFunctionOfMultiplicityNotInsertionOrder() {
        // The highest-multiplicity callers (sites 7) are kept regardless of insertion order.
        List<String> keptA = model.assemble(build(0), SUBJECT).callers().neighbors().stream()
                .map(FixContextPacket.Neighbor::targetId).toList();
        List<String> keptB = model.assemble(build(424242), SUBJECT).callers().neighbors().stream()
                .map(FixContextPacket.Neighbor::targetId).toList();
        assertThat(keptA).isEqualTo(keptB);
        // C006 (i=6 → sites 7, the max multiplicity) is retained.
        assertThat(keptA).contains("java.method:com.example.C006#x()");
    }

    private static String serialize(FixContextPacket packet) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(packet);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
