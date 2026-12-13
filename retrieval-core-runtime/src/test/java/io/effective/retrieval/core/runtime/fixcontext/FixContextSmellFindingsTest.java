package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.runtime.smells.DetectSmellsRequest;
import io.effective.retrieval.core.runtime.smells.GraphSmellService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 268 (T031/T032/T002a — US2 fix-context injection, FR-016..FR-018/SC-005). A java.class/java.method
 * subject carrying a scoped smell surfaces it in the packet's {@code smellFindings} section; a subject with
 * zero findings yields a packet whose section is ABSENT (normalized to null) — byte-identical to pre-feature
 * for that section; the section agrees with {@code detect_smells} (the shared roll-up path).
 */
class FixContextSmellFindingsTest {

    private static final String GEN = "gen-fc268";
    private final FixContextReadModel readModel = new FixContextReadModel();
    private final GraphSmellService smellService = new GraphSmellService();

    @Test
    void classSubjectWithAScopedHubSmellSurfacesItInTheSmellFindingsSection() {
        GraphSnapshot g = classWithMemberHub();
        FixContextPacket packet = readModel.assemble(g, "java.class:C");

        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(packet.smellFindings()).isNotNull();
        assertThat(packet.smellFindings().findings()).isNotEmpty();
        FixContextPacket.SmellFindingView view = packet.smellFindings().findings().stream()
                .filter(v -> v.smellKind().equals("dependency.hub")).findFirst().orElseThrow();
        assertThat(view.smellId()).isNotBlank();
        assertThat(view.confidence()).isEqualTo("EXACT");
        assertThat(view.evidence()).isNotEmpty();
    }

    @Test
    void subjectWithZeroScopedFindingsHasAnAbsentSmellFindingsSection() {
        GraphSnapshot g = cleanMethodGraph();
        FixContextPacket packet = readModel.assemble(g, "java.method:Clean#m");
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        // FR-018/SC-005: empty section normalizes to null (absent JSON key) → byte-identical to pre-feature.
        assertThat(packet.smellFindings()).isNull();
    }

    @Test
    void smellFindingsSectionAbsentOnNonOkEnvelope() {
        GraphSnapshot g = classWithMemberHub();
        // An unsupported-kind subject (a module) → non-ok envelope → no smellFindings.
        FixContextPacket packet = readModel.assemble(g, "build.maven.module:g:modA");
        assertThat(packet.status()).isNotEqualTo(FixContextPacket.STATUS_OK);
        assertThat(packet.smellFindings()).isNull();
    }

    @Test
    void injectedOrphanExclusionUsesTheEntrypointRegistryMatchingDetectSmells() {
        // A zero-inbound java.class that IS a registered entrypoint KIND (java.class registered) must NOT be
        // flagged artifact.orphan in the fix-context section — proving the injection threads the SAME
        // entrypoint-kind exclusion the production detect_smells path uses (not the no-registry default).
        List<Artifact> arts = List.of(javaClass("java.class:Entry", "Entry", "root"));
        GraphSnapshot g = new GraphSnapshotStore().build(GEN, GEN, arts, List.of());

        // Without the registry: the zero-inbound class IS flagged (role.entry-only exclusion, kind not excluded).
        FixContextReadModel bare = new FixContextReadModel();
        assertThat(bare.assemble(g, "java.class:Entry").smellFindings()).isNotNull();

        // With java.class registered as an entrypoint kind: the orphan is excluded → section absent.
        io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry registry = entrypointRegistryFor();
        FixContextReadModel wired = new FixContextReadModel().withSmellRegistries(null, registry);
        assertThat(wired.assemble(g, "java.class:Entry").smellFindings()).isNull();
    }

    private static io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry entrypointRegistryFor() {
        io.effective.retrieval.core.api.plugin.RetrievalPlugin plugin =
                new io.effective.retrieval.core.api.plugin.RetrievalPlugin() {
                    @Override
                    public io.effective.retrieval.core.api.model.PluginDescriptor descriptor() {
                        return new io.effective.retrieval.core.api.model.PluginDescriptor("p", "1", List.of(),
                                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                                List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
                    }

                    @Override
                    public List<io.effective.retrieval.core.api.model.EntrypointKindDeclaration> entrypointKinds() {
                        return List.of(new io.effective.retrieval.core.api.model.EntrypointKindDeclaration(
                                "java.class", List.of(), false));
                    }
                };
        return io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry.build(List.of(plugin));
    }

    @Test
    void fixContextSectionAgreesWithDetectSmellsForTheSameSubject() {
        GraphSnapshot g = classWithMemberHub();
        FixContextPacket packet = readModel.assemble(g, "java.class:C");
        DetectSmellsResult detect = smellService.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:java.class:C", Set.of(), 50, null, null));

        List<String> fixIds = packet.smellFindings().findings().stream()
                .map(FixContextPacket.SmellFindingView::smellId).sorted().toList();
        List<String> detectIds = detect.findings().stream().map(SmellFinding::smellId).sorted().toList();
        assertThat(fixIds).isEqualTo(detectIds);
    }

    // ===== fixtures =====

    private static GraphSnapshot classWithMemberHub() {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(module("build.maven.module:g:modA", "modA"));
        arts.add(javaClass("java.class:C", "C", "modA"));
        arts.add(javaMethod("java.method:C#x", "x", "modA"));
        arts.add(javaMethod("java.method:Y#y", "y", "modA"));
        links.add(declares("java.class:C", "java.method:C#x"));
        links.add(calls("java.method:C#x", "java.method:Y#y"));
        links.add(calls("java.method:Y#y", "java.method:C#x")); // X degree 2 → hub member.
        return new GraphSnapshotStore().build(GEN, GEN, arts, links);
    }

    private static GraphSnapshot cleanMethodGraph() {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(javaClass("java.class:Clean", "Clean", "root"));
        arts.add(javaMethod("java.method:Clean#m", "m", "root"));
        arts.add(javaClass("java.class:Caller", "Caller", "root"));
        links.add(declares("java.class:Clean", "java.method:Clean#m"));
        // m has an inbound caller (not an untested-impact/orphan trigger at this scale).
        links.add(calls("java.class:Caller", "java.method:Clean#m"));
        // Crowd m (degree 1) out of the top-25 hub set with 26 higher-degree noise classes so it is clean.
        for (int i = 0; i < 26; i++) {
            arts.add(javaClass("java.class:N" + i, "N" + i, "root"));
        }
        for (int i = 0; i < 26; i++) {
            links.add(calls("java.class:N" + i, "java.class:N" + ((i + 1) % 26)));
        }
        return new GraphSnapshotStore().build(GEN, GEN, arts, links);
    }

    private static Artifact module(String id, String path) {
        Evidence ev = new Evidence("test", "pom.xml", 1, 1, "s", "fixture", Confidence.EXACT);
        return new Artifact(id, "build.maven.module", path, path, path, path, path, "pom.xml:1", Map.of(),
                "test", GEN, List.of(ev));
    }

    private static Artifact javaClass(String id, String name, String module) {
        Evidence ev = new Evidence("test", name + ".java", 10, 20, "class", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", module, name, "com.example." + name, name, name, name + ".java:10",
                Map.of(), "test", GEN, List.of(ev));
    }

    private static Artifact javaMethod(String id, String name, String module) {
        Evidence ev = new Evidence("test", name + ".java", 12, 14, "method", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.method", module, name, "com.example." + name, name, name, name + ".java:12",
                Map.of(), "test", GEN, List.of(ev));
    }

    private static Link declares(String classId, String methodId) {
        Evidence ev = new Evidence("test", "C.java", 1, 1, "declares", "fixture", Confidence.EXACT);
        return new Link("declares:" + classId + "->" + methodId, classId, methodId, "declares",
                Confidence.EXACT, "fixture", Map.of(), "test", GEN, List.of(ev));
    }

    private static Link calls(String from, String to) {
        Evidence ev = new Evidence("test", "C.java", 1, 1, "calls", "fixture", Confidence.EXACT);
        return new Link("calls:" + from + "->" + to, from, to, "calls", Confidence.EXACT, "fixture", Map.of(),
                "test", GEN, List.of(ev));
    }
}
