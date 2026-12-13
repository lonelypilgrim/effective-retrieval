package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RebindingContext;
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
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.tests.MyBatisPublication420Fixture.table;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 457 (ROADMAP #341, US3): a warm refresh over unchanged sources withdraws the dialect-token phantoms
 * the 0.2.4 fallback published, without {@code --force}, and an unproven loss is still refused.
 */
class MyBatisDialectTokenRuntimeTest {
    private static final String RESOURCE = "/mybatis/dialect-tokens-457/";
    private static final String MAPPER = "src/main/resources/demo/OrdersMapper.xml";
    private static final String NS = "mybatis.statement:demo.Orders.";
    private static final List<String> STATEMENTS = List.of("rowsFrom", "joinRows", "newTable", "oldTable",
            "finalTable", "legitFinal", "lowPriority", "ignore", "control", "bindRows").stream().map(id -> NS + id).toList();
    private static final Set<String> WITHDRAWN = Set.of(table("ROWS"), table("NEW"), table("OLD"),
            table("LOW_PRIORITY"), table("IGNORE"));
    private static final Set<String> KEPT = Set.of(table("FINAL"), table("ORDERS"), table("ITEMS"),
            table("KEPT_TABLE"));
    private static final Map<String, List<String>> PRIOR_ROLES = roles(
            "control", "reads KEPT_TABLE", "finalTable", "reads FINAL", "ignore", "writes IGNORE",
            "joinRows", "reads ITEMS|reads ORDERS|reads ROWS", "legitFinal", "reads FINAL",
            "lowPriority", "writes LOW_PRIORITY", "newTable", "reads NEW", "oldTable", "reads OLD",
            "rowsFrom", "reads ROWS", "bindRows", "reads ROWS");
    private static final Map<String, List<String>> CURRENT_ROLES = roles(
            "control", "reads KEPT_TABLE", "finalTable", "", "ignore", "", "joinRows", "reads ITEMS|reads ORDERS",
            "legitFinal", "reads FINAL", "lowPriority", "", "newTable", "", "oldTable", "", "rowsFrom", "", "bindRows", "");

    @TempDir Path root;
    @TempDir Path fresh;

    @Test
    void aWarmRefreshWithdrawsCapturedPhantomsAndKeepsEveryOtherFact() throws Exception {
        var priorPlugin = previous();
        String generation;
        String hash;
        try (var prior = new MyBatisPublication420Fixture(root, priorPlugin)) {
            var initial = prior.publish();
            generation = initial.generationId();
            assertThat(initial.pluginStatuses()).filteredOn(s -> s.pluginId().equals("mybatis"))
                    .extracting(PluginStatus::version).containsExactly("0.2.4");
            assertThat(roles(prior.graph())).isEqualTo(PRIOR_ROLES);
            prior.assertColdHits(generation, union(WITHDRAWN, KEPT), Set.of());
            hash = prior.cache().entries().get(MAPPER).contentHash();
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
            assertThat(index.cache().entries().get(MAPPER).contentHash()).isEqualTo(hash);
            assertThat(roles(index.graph())).isEqualTo(CURRENT_ROLES);
            WITHDRAWN.forEach(id -> assertThat(index.graph().artifact(id)).as("withdrawn %s", id).isEmpty());
            KEPT.forEach(id -> assertThat(index.graph().artifact(id)).as("kept %s", id).isPresent());
            index.assertExactHits(KEPT, WITHDRAWN);
            index.assertColdHits(refreshed.generationId(), KEPT, WITHDRAWN);
            index.assertFreshParity(fresh, STATEMENTS, union(WITHDRAWN, KEPT), MAPPER);
            index.assertNoEdit(STATEMENTS, union(WITHDRAWN, KEPT));
        }
    }

    @Test
    void withoutTheWithdrawalProofTheSameRefreshIsRefusedAtomically() throws Exception {
        String generation;
        try (var prior = new MyBatisPublication420Fixture(root, previous())) {
            generation = prior.publish().generationId();
        }
        var unproven = new MyBatisRetrievalPlugin() {
            @Override
            public Set<String> reboundArtifactIds(List<Artifact> artifacts, RebindingContext context) {
                return Set.of();
            }
        };

        try (var index = new MyBatisPublication420Fixture(root, unproven)) {
            index.lucene.load(index.workspace());
            var before = index.stores();

            var refused = index.coordinator.index(root);

            assertThat(refused.generationId()).isEqualTo(generation);
            assertThat(refused.diagnostics()).extracting(Diagnostic::code).contains("index.shrink_refused");
            index.assertRetained(before);
            assertThat(roles(index.graph())).isEqualTo(PRIOR_ROLES);
            index.assertColdHits(generation, union(WITHDRAWN, KEPT), Set.of());
        }
    }

    @Test
    void theRealProofRefusesAPhantomWhoseUnchangedTextHasNoDialectConstruct() throws Exception {
        String generation;
        try (var prior = new MyBatisPublication420Fixture(root, previous(true))) {
            generation = prior.publish().generationId();
            assertThat(roles(prior.graph()).get("control")).containsExactly("reads KEPT_TABLE", "reads ROWS");
        }

        try (var index = new MyBatisPublication420Fixture(root, new MyBatisRetrievalPlugin())) {
            index.lucene.load(index.workspace());
            var before = index.stores();

            var refused = index.coordinator.index(root);

            assertThat(refused.generationId()).isEqualTo(generation);
            assertThat(refused.diagnostics()).extracting(Diagnostic::code).contains("index.shrink_refused");
            index.assertRetained(before);
            index.assertColdHits(generation, union(WITHDRAWN, KEPT), Set.of());
        }
    }

    private Previous previous() throws Exception {
        return previous(false);
    }

    private Previous previous(boolean unprovenRows) throws Exception {
        Path mapper = root.resolve(MAPPER);
        Files.createDirectories(mapper.getParent());
        try (InputStream in = Objects.requireNonNull(getClass().getResourceAsStream(
                RESOURCE + "OrdersMapper.xml.fixture"))) {
            Files.copy(in, mapper);
        }
        Path capture = Path.of(Objects.requireNonNull(getClass().getResource(RESOURCE + "captured-0.2.4.json"))
                .toURI());
        GraphSnapshot graph = new GraphSnapshotStore().load(capture);
        assertThat(roles(graph)).isEqualTo(PRIOR_ROLES);
        return new Previous(graph, unprovenRows ? unprovenRows(graph) : List.of());
    }

    /**
     * A fallback-only ROWS read seeded on {@code control}, whose unchanged text never mentions ROWS: the real proof
     * cannot attest it, so the ROWS table is unproven and the net loss is unaccounted.
     */
    private static List<Link> unprovenRows(GraphSnapshot graph) {
        Link real = StreamSupport.stream(graph.linksFrom(NS + "rowsFrom").spliterator(), false).findFirst()
                .orElseThrow();
        String source = NS + "control";
        return List.of(new Link(source + ":reads:" + real.targetId(), source, real.targetId(), real.type(),
                real.confidence(), real.reason(), real.fields(), real.producer(), real.generationId(), real.evidence()));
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

    private static Map<String, List<String>> roles(String... pairs) {
        Map<String, List<String>> roles = new TreeMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            roles.put(pairs[i], pairs[i + 1].isEmpty() ? List.of() : List.of(pairs[i + 1].split("\\|")));
        }
        return roles;
    }

    private static Set<String> union(Set<String> first, Set<String> second) {
        return java.util.stream.Stream.concat(first.stream(), second.stream()).collect(Collectors.toSet());
    }

    /** Replays the captured 0.2.4 facts against identical sources, as 428's PreviousAnalyzer does. */
    private static final class Previous extends MyBatisRetrievalPlugin {
        private final List<Artifact> artifacts;
        private final List<Link> links;

        Previous(GraphSnapshot capture, List<Link> extra) {
            artifacts = StreamSupport.stream(capture.artifacts().spliterator(), false).toList();
            links = java.util.stream.Stream.concat(StreamSupport.stream(capture.artifacts().spliterator(), false)
                    .flatMap(artifact -> StreamSupport.stream(capture.linksFrom(artifact.id()).spliterator(), false)),
                    extra.stream()).toList();
        }

        @Override
        public PluginDescriptor descriptor() {
            var d = super.descriptor();
            return new PluginDescriptor(d.id(), "0.2.4", d.required(), d.optional(), d.artifactKinds(), d.linkTypes(),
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
