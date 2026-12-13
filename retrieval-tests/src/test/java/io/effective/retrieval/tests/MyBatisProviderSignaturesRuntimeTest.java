package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.tests.MyBatisPublication420Fixture.table;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 460 (ROADMAP #343, US4): a warm refresh from a captured 0.2.7 prior over unchanged sources publishes the
 * reads that CharSequence returns, an unused ProviderContext and the default provideSql recover, without
 * {@code --force}, and matches a fresh index.
 */
class MyBatisProviderSignaturesRuntimeTest {
    private static final String RESOURCE = "/mybatis/provider-signatures-460/";
    private static final String SOURCES = "src/main/java/demo/";
    private static final List<String> FILES = List.of("Orders", "SequenceProvider", "ContextProvider",
            "DefaultProvider", "EmptyProvider", "Control");
    private static final String NS = "mybatis.statement:demo.Orders.";
    private static final List<String> STATEMENTS = Stream.of("sequence", "context", "defaulted", "emptyMethod",
            "control").map(id -> NS + id).toList();
    private static final Set<String> GAINED = Set.of(table("SEQUENCE_ORDERS"), table("CONTEXT_ORDERS"),
            table("DEFAULT_ORDERS"), table("EMPTY_METHOD_ORDERS"));
    private static final Set<String> KEPT = Set.of(table("KEPT_ORDERS"));

    @TempDir Path root;
    @TempDir Path fresh;

    @Test
    void aWarmRefreshPublishesTheProvenProviderReadsWithoutForce() throws Exception {
        for (String name : FILES) {
            copy(name + ".java.fixture", root.resolve(SOURCES + name + ".java"));
        }
        Path capture = Path.of(Objects.requireNonNull(getClass().getResource(RESOURCE + "captured-0.2.7.json")).toURI());
        String generation;
        try (var prior = new MyBatisPublication420Fixture(root, new Previous(new GraphSnapshotStore().load(capture)))) {
            var initial = prior.publish();
            generation = initial.generationId();
            assertThat(initial.pluginStatuses()).filteredOn(s -> s.pluginId().equals("mybatis"))
                    .extracting(PluginStatus::version).containsExactly("0.2.7");
            assertThat(roles(prior.graph())).isEqualTo(Map.of("context", List.of(), "control",
                    List.of("reads KEPT_ORDERS"), "defaulted", List.of(), "emptyMethod", List.of(), "sequence",
                    List.of()));
            prior.assertColdHits(generation, KEPT, GAINED);
        }

        try (var index = new MyBatisPublication420Fixture(root, new MyBatisRetrievalPlugin())) {
            index.lucene.load(index.workspace());
            var refreshed = index.coordinator.index(root);

            assertThat(refreshed.diagnostics()).extracting(Diagnostic::code)
                    .doesNotContain("index.shrink_refused", "index.incremental_noop");
            index.assertComplete(refreshed.generationId());
            assertThat(refreshed.generationId()).isNotEqualTo(generation);
            assertThat(refreshed.pluginStatuses()).filteredOn(s -> s.pluginId().equals("mybatis"))
                    .extracting(PluginStatus::version).containsExactly("0.2.9");
            assertThat(roles(index.graph())).isEqualTo(Map.of("context", List.of("reads CONTEXT_ORDERS"), "control",
                    List.of("reads KEPT_ORDERS"), "defaulted", List.of("reads DEFAULT_ORDERS"), "emptyMethod",
                    List.of("reads EMPTY_METHOD_ORDERS"), "sequence", List.of("reads SEQUENCE_ORDERS")));
            assertThat(index.graph().artifact(NS + "defaulted").orElseThrow().fields().get("mybatis.analysis"))
                    .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                    .containsEntry("providerMethod", "provideSql").containsEntry("providerMethodDefaulted", true)
                    .containsEntry("coverage", "COMPLETE");
            Set<String> tables = new HashSet<>(GAINED);
            tables.addAll(KEPT);
            index.assertExactHits(tables, Set.of());
            index.assertColdHits(refreshed.generationId(), tables, Set.of());
            index.assertFreshParity(fresh, STATEMENTS, tables,
                    FILES.stream().map(name -> SOURCES + name + ".java").toArray(String[]::new));
        }
    }

    private void copy(String resource, Path target) throws Exception {
        Files.createDirectories(target.getParent());
        try (InputStream in = Objects.requireNonNull(getClass().getResourceAsStream(RESOURCE + resource))) {
            Files.copy(in, target);
        }
    }

    private static Map<String, List<String>> roles(GraphSnapshot graph) {
        Map<String, List<String>> roles = new TreeMap<>();
        for (String id : STATEMENTS) {
            roles.put(id.substring(NS.length()), StreamSupport.stream(graph.linksFrom(id).spliterator(), false)
                    .filter(link -> link.producer().equals("mybatis") && Set.of("reads", "writes").contains(link.type()))
                    .map(link -> link.type() + " " + link.targetId().substring(link.targetId().lastIndexOf(":") + 1))
                    .sorted().toList());
        }
        return roles;
    }

    /** Replays the captured 0.2.7 facts against identical sources, as features 458 and 459 do. */
    private static final class Previous extends MyBatisRetrievalPlugin {
        private final List<Artifact> artifacts;
        private final List<Link> links;

        Previous(GraphSnapshot capture) {
            artifacts = StreamSupport.stream(capture.artifacts().spliterator(), false).toList();
            links = artifacts.stream()
                    .flatMap(artifact -> StreamSupport.stream(capture.linksFrom(artifact.id()).spliterator(), false))
                    .toList();
        }

        @Override
        public PluginDescriptor descriptor() {
            var d = super.descriptor();
            return new PluginDescriptor(d.id(), "0.2.7", d.required(), d.optional(), d.artifactKinds(), d.linkTypes(),
                    d.diagnostics(), d.integrations(), d.tools(), d.documentation(), d.surfaces(), d.workflows(),
                    d.playbooks(), d.capabilities(), d.configSchema(), d.edgeTypeDeclarations(), d.structuralAttributes());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((project, context) -> artifacts);
        }

        @Override
        public List<LinkExtractor> linkExtractors() {
            return List.of(context -> links);
        }
    }
}
