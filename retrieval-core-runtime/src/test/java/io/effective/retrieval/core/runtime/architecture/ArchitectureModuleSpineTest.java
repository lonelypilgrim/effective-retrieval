package io.effective.retrieval.core.runtime.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ModuleEdge;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ModuleEntry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * T025 (US2, SC-005/FR-013/O-6/G5) — the {@code modules} spine reports per-module exact fields, the
 * {@code artifactCount} EXCLUDING {@code build.maven.module} artifacts (O-6), the in/out dependency counts,
 * the bounded {@code moduleDependencies} edge list, deterministic order, and the G5 root-label join — all on
 * the bounded read path (the throwing-double snapshot proves no {@code linksUnboundedScan}).
 */
class ArchitectureModuleSpineTest {

    private final ArchitectureReadModel model = new ArchitectureReadModel();
    private static final List<Evidence> EV =
            List.of(new Evidence("maven", "pom.xml", 1, 1, "x", "x", Confidence.EXACT));

    private static Artifact module(String groupId, String artifactId, String modulePath, String packaging,
            String parentGa, boolean reactorRoot) {
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put("groupId", groupId);
        fields.put("artifactId", artifactId);
        fields.put("modulePath", modulePath);
        fields.put("packaging", packaging);
        if (parentGa != null) {
            fields.put("parentGa", parentGa);
        }
        fields.put("reactorRoot", reactorRoot);
        return new Artifact("build.maven.module:" + groupId + ":" + artifactId, "build.maven.module", modulePath,
                artifactId, groupId + ":" + artifactId, "Maven module " + artifactId, artifactId, "pom.xml",
                Map.copyOf(fields), "maven", "generation-test", EV);
    }

    private static Artifact contained(String id, String kind, String module) {
        return new Artifact(id, kind, module, id, id, id, id, "src/" + id + ".java", Map.of(), "test",
                "generation-test", EV);
    }

    private static Link dep(String fromId, String toId, List<String> scopes) {
        return new Link(fromId + ":declares_dependency:" + toId, fromId, toId, "declares_dependency",
                Confidence.EXACT, "dep", Map.of("scopes", scopes), "maven", "generation-test", EV);
    }

    private static ModuleEntry entry(List<ModuleEntry> entries, String modulePath) {
        return entries.stream().filter(e -> e.modulePath().equals(modulePath)).findFirst().orElseThrow();
    }

    @Test
    void reportsPerModuleFieldsCountsAndEdges() {
        String api = "build.maven.module:org.example:example-api";
        String web = "build.maven.module:org.example:example-web";
        String webapp = "build.maven.module:org.example:example-webapp";

        List<Artifact> artifacts = new ArrayList<>(List.of(
                module("org.example", "example", "root", "pom", null, true),
                module("org.example", "example-api", "api", "jar", "org.example:example", false),
                module("org.example", "example-web", "web", "jar", "org.example:example", false),
                module("org.example", "example-webapp", "webapp", "war", "org.example:example", false),
                // contained artifacts: 2 in api, 1 in web, 1 at root.
                contained("java.class:com.x.A", "java.class", "api"),
                contained("java.method:com.x.A#m()", "java.method", "api"),
                contained("java.class:com.x.W", "java.class", "web"),
                contained("java.class:com.x.Root", "java.class", "root")));
        List<Link> links = List.of(
                dep(web, api, List.of("compile")),
                dep(webapp, api, List.of("compile")),
                dep(webapp, web, List.of("compile")));

        GraphSnapshot snapshot = noUnbounded(new GraphSnapshotStore()
                .build("generation-test", "generation-test", artifacts, links));
        ArchitectureOverview overview = model.overview(snapshot, ArchitectureFixtures.manifest(8, Map.of(), Map.of()),
                null);

        List<ModuleEntry> entries = overview.modules().modules();
        assertThat(entries).extracting(ModuleEntry::modulePath)
                .containsExactlyInAnyOrder("root", "api", "web", "webapp");

        ModuleEntry apiEntry = entry(entries, "api");
        assertThat(apiEntry.groupId()).isEqualTo("org.example");
        assertThat(apiEntry.artifactId()).isEqualTo("example-api");
        assertThat(apiEntry.packaging()).isEqualTo("jar");
        assertThat(apiEntry.parentGa()).isEqualTo("org.example:example");
        assertThat(apiEntry.reactorRoot()).isFalse();
        assertThat(apiEntry.internalDependencyCount()).isEqualTo(0); // api depends on nothing
        assertThat(apiEntry.dependentCount()).isEqualTo(2); // web + webapp depend on api
        // O-6: artifactCount counts the 2 contained java artifacts in api, NOT the build.maven.module node.
        assertThat(apiEntry.artifactCount()).isEqualTo(2);

        ModuleEntry webapp2 = entry(entries, "webapp");
        assertThat(webapp2.internalDependencyCount()).isEqualTo(2); // webapp → api, web
        assertThat(webapp2.dependentCount()).isEqualTo(0);

        // G5 root join: the root-level java.class groups under modulePath "root", excluding the module node.
        ModuleEntry rootEntry = entry(entries, "root");
        assertThat(rootEntry.artifactCount()).isEqualTo(1);
        assertThat(rootEntry.reactorRoot()).isTrue();

        // Bounded moduleDependencies edge list (3 edges).
        assertThat(overview.modules().edges()).extracting(ModuleEdge::from, ModuleEdge::to)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(web, api),
                        org.assertj.core.groups.Tuple.tuple(webapp, api),
                        org.assertj.core.groups.Tuple.tuple(webapp, web));
        assertThat(overview.modules().truncated()).isFalse();
    }

    @Test
    void modulesAreOrderedByArtifactCountDescThenModulePathAsc() {
        List<Artifact> artifacts = new ArrayList<>(List.of(
                module("g", "a", "a", "jar", null, false),
                module("g", "b", "b", "jar", null, false),
                contained("java.class:A1", "java.class", "b"),
                contained("java.class:A2", "java.class", "b"),
                contained("java.class:A3", "java.class", "a")));
        GraphSnapshot snapshot = noUnbounded(new GraphSnapshotStore()
                .build("generation-test", "generation-test", artifacts, List.of()));
        ArchitectureOverview overview = model.overview(snapshot,
                ArchitectureFixtures.manifest(5, Map.of(), Map.of()), null);
        // b has 2 contained, a has 1 → b first (count desc).
        assertThat(overview.modules().modules()).extracting(ModuleEntry::modulePath)
                .containsExactly("b", "a");
    }

    @Test
    void equalArtifactCountModulesTieBreakOnModulePathAscending() {
        // Gate-3 finding E — two modules with the SAME artifactCount (0) must be ordered by the modulePath
        // tie-break (ascending): "alpha" before "zeta", deterministically, NOT insertion order.
        List<Artifact> artifacts = new ArrayList<>(List.of(
                module("g", "zeta", "zeta", "jar", null, false),
                module("g", "alpha", "alpha", "jar", null, false)));
        GraphSnapshot snapshot = noUnbounded(new GraphSnapshotStore()
                .build("generation-test", "generation-test", artifacts, List.of()));
        ArchitectureOverview overview = model.overview(snapshot,
                ArchitectureFixtures.manifest(2, Map.of(), Map.of()), null);
        assertThat(overview.modules().modules()).extracting(ModuleEntry::modulePath)
                .containsExactly("alpha", "zeta");
    }

    private static GraphSnapshot noUnbounded(GraphSnapshot delegate) {
        return new ArchitectureFixtures.NoUnboundedScanSnapshot(delegate);
    }
}
