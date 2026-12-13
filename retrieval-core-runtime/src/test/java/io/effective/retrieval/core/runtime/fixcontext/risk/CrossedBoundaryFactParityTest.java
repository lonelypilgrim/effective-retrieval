package io.effective.retrieval.core.runtime.fixcontext.risk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.FixContextReadModel;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 189 (FR-012) — the EMPIRICAL non-divergence backstop: for every matrix fixture the
 * {@code crossed_boundary_count} fact equals the served packet's feature-155 {@code crossModule}
 * projection's distinct-module count ({@code packet.crossModule().modules().size()}), computed over the
 * SAME snapshot, the SAME in-scope subject artifact, and neighbor lists with the same {@code targetId}
 * topology. The STRUCTURAL guarantee is the threaded {@code subjectArtifact} (plan D4); this test catches
 * any future drift between the two replicas.
 *
 * <p>EXCLUDED rows (plan-critique M2): null snapshot and null neighbor lists — {@code crossModule} has no
 * guards for either (production never passes them) while the fact provider guards both for the FR-014
 * never-throws contract; those cases live in {@code RiskFactProviderTest} only.
 */
class CrossedBoundaryFactParityTest {

    private static final List<Evidence> EV =
            List.of(new Evidence("java-source", "X.java", 1, 2, "x", "x", Confidence.EXACT));

    private final FixContextReadModel model = new FixContextReadModel();
    private final RiskFactProvider provider = new RiskFactProvider();

    private static Artifact method(String id, String module) {
        return new Artifact(id, "java.method", module, id, id, id, id, "src/" + module + "/X.java", Map.of(),
                "java-source", "generation-test", EV);
    }

    private static Link calls(String fromId, String toId) {
        return new Link(fromId + ":calls:" + toId, fromId, toId, "calls", Confidence.EXACT, "calls",
                Map.of(), "java-source", "generation-test", EV);
    }

    private static GraphSnapshot snapshot(List<Artifact> artifacts, List<Link> links) {
        return new GraphSnapshotStore().build("generation-test", "generation-test", artifacts, links);
    }

    /**
     * Asserts fact == projection (and the exact expected count) for a subject with the given caller/callee
     * ids. The fact side receives the SAME subject artifact instance the snapshot serves and neighbor lists
     * with the same {@code targetId}s the read model derives from the {@code calls} links.
     */
    private void assertParity(GraphSnapshot snap, String subjectId,
                              List<String> callerIds, List<String> calleeIds, int expected) {
        FixContextPacket packet = model.assemble(snap, subjectId);
        int projection = packet.crossModule().modules().size();

        Artifact subjectArtifact = snap.artifact(subjectId).orElseThrow();
        RiskFacts facts = provider.derive(snap, subjectId, subjectArtifact, null,
                neighbors(callerIds), neighbors(calleeIds), null, java.util.Set.of());

        assertThat(projection).as("crossModule projection").isEqualTo(expected);
        assertThat(facts.crossedBoundaryCount()).as("fact == projection").isEqualTo(projection);
    }

    private static List<Neighbor> neighbors(List<String> ids) {
        List<Neighbor> out = new ArrayList<>();
        for (String id : ids) {
            out.add(new Neighbor(id, "java.method", id, "EXACT", "exact-member", 1, false));
        }
        return out;
    }

    @Test
    void multiModuleCrossingMatchesProjection() {
        String subject = "java.method:com.web.W#m()";
        String caller = "java.method:com.api.A#c()";
        String callee = "java.method:com.svc.S#s()";
        GraphSnapshot snap = snapshot(
                List.of(method(subject, "web"), method(caller, "api"), method(callee, "svc")),
                List.of(calls(caller, subject), calls(subject, callee)));
        assertParity(snap, subject, List.of(caller), List.of(callee), 2);
    }

    @Test
    void sameOtherModuleDedupMatchesProjection() {
        String subject = "java.method:com.web.W#m()";
        String caller = "java.method:com.api.A#c()";
        String callee = "java.method:com.api.B#s()";
        GraphSnapshot snap = snapshot(
                List.of(method(subject, "web"), method(caller, "api"), method(callee, "api")),
                List.of(calls(caller, subject), calls(subject, callee)));
        assertParity(snap, subject, List.of(caller), List.of(callee), 1);
    }

    @Test
    void allSameModuleMatchesProjectionAtZero() {
        String subject = "java.method:com.web.W#m()";
        String caller = "java.method:com.web.A#c()";
        String callee = "java.method:com.web.B#s()";
        GraphSnapshot snap = snapshot(
                List.of(method(subject, "web"), method(caller, "web"), method(callee, "web")),
                List.of(calls(caller, subject), calls(subject, callee)));
        assertParity(snap, subject, List.of(caller), List.of(callee), 0);
    }

    @Test
    void rootSubjectMatchesProjectionAtZeroDespiteCrossNeighbors() {
        // No fabricated boundary — both replicas guard the root/blank subject identically.
        String subject = "java.method:com.root.R#m()";
        String caller = "java.method:com.api.A#c()";
        GraphSnapshot snap = snapshot(
                List.of(method(subject, "root"), method(caller, "api")),
                List.of(calls(caller, subject)));
        assertParity(snap, subject, List.of(caller), List.of(), 0);
    }

    @Test
    void emptyNeighborListsMatchProjectionAtZero() {
        String subject = "java.method:com.web.W#m()";
        GraphSnapshot snap = snapshot(List.of(method(subject, "web")), List.of());
        assertParity(snap, subject, List.of(), List.of(), 0);
    }

    @Test
    void callerOnlyCrossingMatchesProjection() {
        String subject = "java.method:com.web.W#m()";
        String caller = "java.method:com.api.A#c()";
        GraphSnapshot snap = snapshot(
                List.of(method(subject, "web"), method(caller, "api")),
                List.of(calls(caller, subject)));
        assertParity(snap, subject, List.of(caller), List.of(), 1);
    }

    @Test
    void calleeOnlyCrossingMatchesProjection() {
        String subject = "java.method:com.web.W#m()";
        String callee = "java.method:com.api.B#s()";
        GraphSnapshot snap = snapshot(
                List.of(method(subject, "web"), method(callee, "api")),
                List.of(calls(subject, callee)));
        assertParity(snap, subject, List.of(), List.of(callee), 1);
    }

    @Test
    void rootModuleNeighborReadsAsRootCrossingInBothReplicas() {
        // The "absent → root" default's SERVABLE form: GraphSnapshotStore drops dangling links, so the
        // packet can never carry a genuinely-absent neighbor — the production-reachable equivalent is a
        // neighbor whose module is "root" (blank-coerced). Both replicas count it as a distinct crossing
        // for the non-root subject: {api, root} = 2. The genuinely-ABSENT artifact row (provider passes a
        // neighbor id the snapshot does not resolve) lives in RiskFactProviderTest only — same exclusion
        // class as the null rows above.
        String subject = "java.method:com.web.W#m()";
        String caller = "java.method:com.api.A#c()";
        String rootCallee = "java.method:com.root.R#g()";
        GraphSnapshot snap = snapshot(
                List.of(method(subject, "web"), method(caller, "api"), method(rootCallee, "root")),
                List.of(calls(caller, subject), calls(subject, rootCallee)));
        assertParity(snap, subject, List.of(caller), List.of(rootCallee), 2);
    }
}
