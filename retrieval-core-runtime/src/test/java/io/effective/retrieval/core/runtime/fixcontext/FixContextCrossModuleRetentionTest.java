package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 155 gate-3 D1 (FR-015, mirrors 153's {@code FixContextReadModelRiskRetentionTest}) — the scalar
 * {@code crossModule} block is RETAINED byte-intact through {@code enforceResponseSize}: a response forced
 * over the 262144 ceiling trims the neighbor LISTS (callees, then callers) but the {@code crossModule}
 * projection survives unchanged via ALL FOUR {@code with*} helpers. Before the D1 fix the {@code with*}
 * helpers rebuilt the packet via the deleted 11-arg back-compat overload, silently resetting
 * {@code crossModule} to {@link FixContextPacket.CrossModule#EMPTY} on every oversized packet — this test
 * fails on that regression and passes once the helpers thread {@code p.crossModule()}.
 */
class FixContextCrossModuleRetentionTest {

    private static final int CEILING = 262_144;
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
    void crossModuleSurvivesListTrimmingByteIntact() {
        String pad = "x".repeat(3000);
        String subject = "java.method:com.web." + pad + ".W#m()";

        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        artifacts.add(method(subject, "web"));

        // Many callers in module "api" + many callees in module "core" → cross-module on BOTH directions,
        // with very long ids → push the serialized packet over the ceiling, forcing list trims.
        for (int i = 0; i < 40; i++) {
            String caller = "java.method:com.api." + pad + ".C" + i + "#x()";
            artifacts.add(method(caller, "api"));
            links.add(calls(caller, subject));
            String callee = "java.method:com.core." + pad + ".D" + i + "#y()";
            artifacts.add(method(callee, "core"));
            links.add(calls(subject, callee));
        }
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .build("generation-test", "generation-test", artifacts, links);

        FixContextPacket packet = model.assemble(snapshot, subject);

        // The lists were actually trimmed (truncation discipline) — confirm the trim engaged.
        assertThat(packet.callers().truncated() || packet.callees().truncated()
                || packet.callers().omittedCount() > 0 || packet.callees().omittedCount() > 0).isTrue();
        // Re-serialize: within the ceiling.
        assertThat(serializedSize(packet)).isLessThanOrEqualTo(CEILING);

        // The crossModule block reflects the TRUE pre-cap signal even after the lists were trimmed: the
        // subject is in "web", all 40 callers are cross-module (api), all 40 callees are cross-module (core),
        // and the distinct neighbor module set is sorted [api, core] — NOT reset to EMPTY by the trim path.
        FixContextPacket.CrossModule cm = packet.crossModule();
        assertThat(cm).isNotEqualTo(FixContextPacket.CrossModule.EMPTY);
        assertThat(cm.subjectModule()).isEqualTo("web");
        assertThat(cm.crossModuleCallerCount()).isEqualTo(40);
        assertThat(cm.crossModuleCalleeCount()).isEqualTo(40);
        assertThat(cm.modules()).containsExactly("api", "core");
    }

    /**
     * Feature 156 (T017 / FR-008/SC-005) — crossModule survives a P-REORDERED + LOWEST-P-BYTE-TRIMMED packet
     * (the new 156 trim paths), not just the pre-156 display-last trim. The fixture has multi-call-site callers
     * (so selection P-reorders) AND long ids (so the byte ceiling fires the lowest-P single-edge trim).
     */
    @Test
    void crossModuleSurvivesPReorderedAndLowestPByteTrim() {
        String pad = "x".repeat(3000);
        String subject = "java.method:com.web." + pad + ".W#m()";
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        artifacts.add(method(subject, "web"));
        // 60 callers in "api" (forces the COUNT cap + P selection); a few multi-call-site (P-reorder).
        for (int i = 0; i < 60; i++) {
            String caller = "java.method:com.api." + pad + ".C" + String.format("%03d", i) + "#x()";
            artifacts.add(method(caller, "api"));
            int sites = (i % 5 == 0) ? 3 : 1; // every 5th caller is multi-site
            for (int s = 0; s < sites; s++) {
                links.add(new Link(caller + ":calls:" + subject + "@" + s, caller, subject, "calls",
                        Confidence.EXACT, "calls", Map.of(), "java-source", "generation-test", EV));
            }
        }
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .build("generation-test", "generation-test", artifacts, links);
        FixContextPacket packet = model.assemble(snapshot, subject);

        // Both truncation paths engaged (count cap → 50 kept; byte ceiling → lowest-P trims).
        assertThat(packet.callers().truncated()).isTrue();
        assertThat(serializedSize(packet)).isLessThanOrEqualTo(CEILING);
        // crossModule survives byte-intact through the P-reordered + byte-trimmed packet.
        FixContextPacket.CrossModule cm = packet.crossModule();
        assertThat(cm).isNotEqualTo(FixContextPacket.CrossModule.EMPTY);
        assertThat(cm.subjectModule()).isEqualTo("web");
        // crossModule is the TRUE pre-cap signal (computed over ALL 60 caller neighbors, like blastRadius) —
        // it survives byte-intact through the P-reorder + byte trim, NOT reset to the kept-set size or EMPTY.
        assertThat(cm.crossModuleCallerCount()).isEqualTo(60);
        assertThat(cm.modules()).containsExactly("api");
    }

    private static int serializedSize(FixContextPacket packet) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(packet).length;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
