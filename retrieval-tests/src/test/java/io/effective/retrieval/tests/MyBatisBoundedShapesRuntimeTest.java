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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.tests.MyBatisPublication420Fixture.table;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 459 (ROADMAP #342, US4): a warm refresh from a captured 0.2.6 prior over unchanged sources publishes the
 * roles that literal binds, repeatable foreach forms and arm seeding recover, without {@code --force}; a table that
 * 0.2.7 no longer derives (a bound root that 0.2.6 resolved from a configured key) is refused, not dropped.
 */
class MyBatisBoundedShapesRuntimeTest {
    private static final String RESOURCE = "/mybatis/bounded-shapes-459/";
    private static final String MAPPER = "src/main/resources/demo/OrdersMapper.xml";
    private static final String PROFILE = "retrieval-profile.yml";
    private static final String NS = "mybatis.statement:demo.Orders.";
    private static final List<String> STATEMENTS = Stream.of("bindLiteral", "whereEach", "unionEach", "early",
            "cases", "control").map(id -> NS + id).toList();
    private static final Set<String> GAINED = Set.of(table("ORDERS"), table("AUDIT"), table("LATE_C"), table("ORA_T"));
    private static final Set<String> KEPT = Set.of(table("WHERE_ORDERS"), table("EARLY_ORDERS"), table("DFLT_T"),
            table("KEPT_TABLE"));
    private static final Map<String, List<String>> PRIOR_ROLES = roles(
            "bindLiteral", "", "cases", "reads DFLT_T", "control", "reads KEPT_TABLE", "early", "reads EARLY_ORDERS",
            "unionEach", "", "whereEach", "reads WHERE_ORDERS");
    private static final Map<String, List<String>> CURRENT_ROLES = roles(
            "bindLiteral", "reads ORDERS", "cases", "reads DFLT_T|reads ORA_T", "control", "reads KEPT_TABLE",
            "early", "reads EARLY_ORDERS|reads LATE_C", "unionEach", "reads AUDIT", "whereEach", "reads WHERE_ORDERS");

    @TempDir Path root;
    @TempDir Path fresh;

    @Test
    void aWarmRefreshPublishesTheRecoveredRolesWithoutForce() throws Exception {
        String generation;
        try (var prior = new MyBatisPublication420Fixture(root, previous("OrdersMapper.xml.fixture",
                "captured-0.2.6.json", false))) {
            var initial = prior.publish();
            generation = initial.generationId();
            assertThat(initial.pluginStatuses()).filteredOn(s -> s.pluginId().equals("mybatis"))
                    .extracting(PluginStatus::version).containsExactly("0.2.6");
            assertThat(roles(prior.graph(), STATEMENTS)).isEqualTo(PRIOR_ROLES);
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
            assertThat(roles(index.graph(), STATEMENTS)).isEqualTo(CURRENT_ROLES);
            Set<String> tables = union(GAINED, KEPT);
            tables.forEach(id -> assertThat(index.graph().artifact(id)).as("published %s", id).isPresent());
            index.assertExactHits(tables, Set.of());
            index.assertColdHits(refreshed.generationId(), tables, Set.of());
            index.assertFreshParity(fresh, STATEMENTS, tables, MAPPER);
        }
    }

    @Test
    void aTableThatTheNewAnalysisNoLongerDerivesIsRefusedNotDropped() throws Exception {
        // Only the loss: the shrink guard counts artifacts net, so gains in the same run would offset it.
        List<String> statements = List.of(NS + "bindRoot", NS + "control");
        String generation;
        try (var prior = new MyBatisPublication420Fixture(root, previous("OrdersMapperBindRootOnly.xml.fixture",
                "captured-0.2.6-bindroot-only.json", true))) {
            generation = prior.publish().generationId();
            assertThat(roles(prior.graph(), statements)).containsEntry("bindRoot", List.of("reads CFG_TABLE"));
        }

        try (var index = new MyBatisPublication420Fixture(root, new MyBatisRetrievalPlugin())) {
            index.lucene.load(index.workspace());
            var before = index.stores();

            var refused = index.coordinator.index(root);

            assertThat(refused.generationId()).isEqualTo(generation);
            assertThat(refused.diagnostics()).extracting(Diagnostic::code).contains("index.shrink_refused");
            index.assertRetained(before);
            assertThat(roles(index.graph(), statements)).containsEntry("bindRoot", List.of("reads CFG_TABLE"));
            index.assertColdHits(generation, Set.of(table("CFG_TABLE"), table("KEPT_TABLE")), GAINED);
        }
    }

    private Previous previous(String mapper, String capture, boolean profile) throws Exception {
        copy(mapper, root.resolve(MAPPER));
        if (profile) {
            copy("retrieval-profile.yml.fixture", root.resolve(PROFILE));
        }
        Path file = Path.of(Objects.requireNonNull(getClass().getResource(RESOURCE + capture)).toURI());
        return new Previous(new GraphSnapshotStore().load(file));
    }

    private void copy(String resource, Path target) throws Exception {
        Files.createDirectories(target.getParent());
        try (InputStream in = Objects.requireNonNull(getClass().getResourceAsStream(RESOURCE + resource))) {
            Files.copy(in, target);
        }
    }

    private static Map<String, List<String>> roles(GraphSnapshot graph, List<String> statements) {
        Map<String, List<String>> roles = new TreeMap<>();
        for (String id : statements) {
            roles.put(id.substring(NS.length()), StreamSupport.stream(graph.linksFrom(id).spliterator(), false)
                    .filter(link -> link.producer().equals("mybatis") && Set.of("reads", "writes").contains(link.type()))
                    .map(link -> link.type() + " " + link.targetId().substring(link.targetId().lastIndexOf(":") + 1))
                    .sorted().toList());
        }
        return roles;
    }

    private static Map<String, List<String>> roles(String... pairs) {
        Map<String, List<String>> roles = new TreeMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            roles.put(pairs[i], pairs[i + 1].isEmpty() ? List.of() : List.of(pairs[i + 1].split("\\|")));
        }
        return roles;
    }

    private static Set<String> union(Set<String> first, Set<String> second) {
        return Stream.concat(first.stream(), second.stream()).collect(Collectors.toSet());
    }

    /** Replays the captured 0.2.6 facts against identical sources, as 458's replay plugin does. */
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
            return new PluginDescriptor(d.id(), "0.2.6", d.required(), d.optional(), d.artifactKinds(), d.linkTypes(),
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
