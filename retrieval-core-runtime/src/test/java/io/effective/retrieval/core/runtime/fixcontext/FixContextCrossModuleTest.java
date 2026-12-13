package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * T030 (US3, SC-007/FR-015/016/G6/G2) — the standalone {@code crossModule} field reports the subject's
 * module, the caller/callee cross-module counts, and the distinct sorted neighbor modules — derived over
 * {@code calls} neighbors only via a bounded {@code snapshot.artifact(id)} re-read (G6). The
 * {@code moduleDependencyKnown} key is ABSENT (G2). A root/DEFAULTED subject reports {@code root}/0/empty.
 */
class FixContextCrossModuleTest {

    private final FixContextReadModel model = new FixContextReadModel();
    private static final List<Evidence> EV =
            List.of(new Evidence("java-source", "X.java", 1, 2, "x", "x", Confidence.EXACT));

    private static Artifact method(String id, String module) {
        return new Artifact(id, "java.method", module, id, id, id, id, "src/" + module + "/X.java", Map.of(),
                "java-source", "generation-test", EV);
    }

    private static Link calls(String fromId, String toId) {
        return new Link(fromId + ":calls:" + toId, fromId, toId, "calls", Confidence.EXACT, "calls",
                Map.of(), "java-source", "generation-test", EV);
    }

    @Test
    void crossModuleCountsCallerInOtherModuleAndCalleeInSameModule() {
        String subject = "java.method:com.web.W#m()";
        String callerInApi = "java.method:com.api.A#caller()";
        String calleeInWeb = "java.method:com.web.W2#callee()";
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-test", "generation-test",
                List.of(method(subject, "web"), method(callerInApi, "api"), method(calleeInWeb, "web")),
                List.of(calls(callerInApi, subject), calls(subject, calleeInWeb)));

        FixContextPacket packet = model.assemble(snapshot, subject);
        FixContextPacket.CrossModule cm = packet.crossModule();
        assertThat(cm.subjectModule()).isEqualTo("web");
        assertThat(cm.crossModuleCallerCount()).isEqualTo(1); // caller in api
        assertThat(cm.crossModuleCalleeCount()).isEqualTo(0); // callee in web (same module)
        assertThat(cm.modules()).containsExactly("api"); // distinct, sorted
    }

    @Test
    void rootSubjectReportsRootAndZeroCountsWithEmptyModules() {
        // The subject's containing artifact has a blank module → coerced to "root" (DEFAULTED case).
        String subject = "java.method:com.root.R#m()";
        String callerInApi = "java.method:com.api.A#caller()";
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-test", "generation-test",
                List.of(method(subject, "root"), method(callerInApi, "api")),
                List.of(calls(callerInApi, subject)));

        FixContextPacket packet = model.assemble(snapshot, subject);
        FixContextPacket.CrossModule cm = packet.crossModule();
        assertThat(cm.subjectModule()).isEqualTo("root");
        assertThat(cm.crossModuleCallerCount()).isZero();
        assertThat(cm.crossModuleCalleeCount()).isZero();
        assertThat(cm.modules()).isEmpty(); // no fabricated boundary for a root subject
    }

    @Test
    void aNeighborWithBlankModuleCountsAsRootNotAFabricatedModule() {
        String subject = "java.method:com.web.W#m()";
        // neighbor's module is "root" (blank coerced); subject is in "web" → root is a distinct module here.
        String calleeAtRoot = "java.method:com.root.R#callee()";
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-test", "generation-test",
                List.of(method(subject, "web"), method(calleeAtRoot, "root")),
                List.of(calls(subject, calleeAtRoot)));

        FixContextPacket packet = model.assemble(snapshot, subject);
        FixContextPacket.CrossModule cm = packet.crossModule();
        assertThat(cm.subjectModule()).isEqualTo("web");
        assertThat(cm.crossModuleCalleeCount()).isEqualTo(1);
        assertThat(cm.modules()).containsExactly("root");
    }

    @Test
    void moduleDependencyKnownKeyIsAbsentFromTheSerializedCrossModule() throws Exception {
        String subject = "java.method:com.web.W#m()";
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-test", "generation-test",
                List.of(method(subject, "web")), List.of());
        FixContextPacket packet = model.assemble(snapshot, subject);
        String json = new com.fasterxml.jackson.databind.ObjectMapper()
                .writeValueAsString(packet.crossModule());
        assertThat(json).doesNotContain("moduleDependencyKnown");
    }
}
