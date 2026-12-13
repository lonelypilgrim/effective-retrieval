package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseResult;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.entrypointxml.EntrypointXmlRetrievalPlugin;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.spring.SpringBeansRetrievalPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 510 (SC-001, US1/US2) — end to end through the real IndexingCoordinator with java-source,
 * spring-beans and entrypoint-xml, and the shared service layer. A route that names its handler by bean id
 * reaches the bean's declaration and, when it names a method, the Java method, which {@code
 * trace_boundary_flow} returns as the terminal. A method-less route reaches the bean, and the bean's own
 * {@code configured_as} reaches the class. An annotated bean resolves the same way. A miss is an index-time
 * INFO, and every emitted link is stored (none dropped as dangling). Synthetic {@code com.acme} only.
 */
class XmlHandlerBeanRefRuntimeTest {

    private static final String SUBMIT = "entrypoint.profile:config/routes.xml#submitOrder";
    private static final String BROWSE = "entrypoint.profile:config/routes.xml#browseOrders";
    private static final String SHIP = "entrypoint.profile:config/routes.xml#shipOrder";
    private static final String LOST = "entrypoint.profile:config/routes.xml#lostRoute";
    private static final String SUBMIT_METHOD = "java.method:com.acme.order.SubmitOrderHandler#submit(String)";

    @TempDir
    Path projectRoot;

    private List<RetrievalPlugin> plugins;
    private GraphSnapshot snapshot;

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    @BeforeEach
    void indexTheFixture() throws Exception {
        write("src/main/java/com/acme/order/SubmitOrderHandler.java",
                "package com.acme.order;\n"
                        + "public class SubmitOrderHandler {\n"
                        + "  public String submit(String orderId) { return orderId; }\n"
                        + "}\n");
        write("src/main/java/com/acme/order/BrowseOrdersHandler.java",
                "package com.acme.order;\n"
                        + "public class BrowseOrdersHandler {\n"
                        + "  public String browse() { return \"orders\"; }\n"
                        + "}\n");
        write("src/main/java/com/acme/order/ShipOrderHandler.java",
                "package com.acme.order;\n"
                        + "import org.springframework.stereotype.Component;\n"
                        + "@Component(\"shipHandler\")\n"
                        + "public class ShipOrderHandler {\n"
                        + "  public String ship(String orderId) { return orderId; }\n"
                        + "}\n");
        write("src/main/resources/beans.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<beans xmlns=\"http://www.springframework.org/schema/beans\">\n"
                        + "  <bean id=\"orderHandler\" class=\"com.acme.order.SubmitOrderHandler\"/>\n"
                        + "  <bean id=\"browseHandler\" class=\"com.acme.order.BrowseOrdersHandler\"/>\n"
                        + "</beans>\n");
        write("config/routes.xml",
                "<routes>\n"
                        + "  <route name=\"submitOrder\" handler=\"orderHandler\" method=\"submit\"/>\n"
                        + "  <route name=\"browseOrders\" handler=\"browseHandler\"/>\n"
                        + "  <route name=\"shipOrder\" handler=\"shipHandler\" method=\"ship\"/>\n"
                        + "  <route name=\"lostRoute\" handler=\"noSuchBean\" method=\"go\"/>\n"
                        + "</routes>\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - files: [\"**/routes.xml\"]\n"
                        + "        element: route\n"
                        + "        idAttributes: [name]\n"
                        + "        handler:\n"
                        + "          classAttribute: handler\n"
                        + "          methodAttribute: method\n");
        plugins = List.of(new JavaSourceRetrievalPlugin(), new SpringBeansRetrievalPlugin(),
                new EntrypointXmlRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(), new IndexingManifestStore(),
                plugins).index(projectRoot);
        snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    private RetrievalService service() {
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
        service.loadStoredIndex(projectRoot);
        return service;
    }

    private Stream<Link> links() {
        return StreamSupport.stream(snapshot.linksUnboundedScan().spliterator(), false);
    }

    private Set<String> targets(String source, String type) {
        return links().filter(l -> l.sourceId().equals(source) && l.type().equals(type)).map(Link::targetId)
                .collect(Collectors.toSet());
    }

    @Test
    void aBeanIdRouteWithAMethodTracesToTheJavaMethod() {
        assertThat(targets(SUBMIT, "entrypoint.profile.handler_bean")).containsExactly("spring.bean:orderHandler");
        assertThat(targets(SUBMIT, "entrypoint.profile.handled_by")).containsExactly(SUBMIT_METHOD);

        EntrypointTraceResult trace = service().traceFromEntrypoint(SUBMIT, null, RetrievalControls.defaults(),
                null);

        var candidate = trace.candidates().stream().filter(c -> c.artifactId().equals(SUBMIT)).findFirst()
                .orElseThrow();
        assertThat(candidate.handler()).isNotNull();
        assertThat(candidate.handler().artifactId()).isEqualTo(SUBMIT_METHOD);
        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("entrypoint.unresolved_handler", "entrypoint.ambiguous_handler");
    }

    @Test
    void aMethodLessRouteReachesTheBeanAndThroughItTheClass() {
        assertThat(targets(BROWSE, "entrypoint.profile.handler_bean")).containsExactly("spring.bean:browseHandler");
        assertThat(targets(BROWSE, "entrypoint.profile.handled_by")).isEmpty();

        TraverseResult walk = service().traverse(new TraverseQuery(BROWSE, null, 2, 50, Set.of(),
                TraverseDirection.FORWARD));

        assertThat(walk.paths()).anySatisfy(p -> {
            assertThat(p.linkTypes()).containsExactly("entrypoint.profile.handler_bean", "configured_as");
            assertThat(p.artifactIds()).last().isEqualTo("java.class:com.acme.order.BrowseOrdersHandler");
        });
    }

    @Test
    void anAnnotatedBeanResolvesTheSameWay() {
        assertThat(targets(SHIP, "entrypoint.profile.handler_bean")).containsExactly("spring.bean:shipHandler");
        assertThat(targets(SHIP, "entrypoint.profile.handled_by"))
                .containsExactly("java.method:com.acme.order.ShipOrderHandler#ship(String)");
    }

    @Test
    void aMissIsAnIndexTimeInfoAndMintsNoLink() {
        assertThat(links().filter(l -> l.sourceId().equals(LOST))).isEmpty();

        IndexingManifest manifest = new IndexingManifestStore().load(IndexingCoordinator.manifestPath(projectRoot))
                .orElseThrow();
        assertThat(manifest.diagnostics()).filteredOn(d -> d.code().equals("entrypoint.profile.handler_ref_unresolved"))
                .singleElement().satisfies(d -> {
                    assertThat(d.affectedArtifactIds()).containsExactly(LOST);
                    assertThat(d.details()).containsEntry("handlerRef", "noSuchBean")
                            .containsEntry("path", "config/routes.xml");
                });
    }

    @Test
    void aReIndexThatChangesOnlyTheBeansFileReLinksTheRoutes() throws Exception {
        // Spec edge case "Incremental": routes.xml is untouched; the bean behind submitOrder is renamed and
        // browseHandler's class changes. The link pass re-links the routes from the current beans.
        write("src/main/resources/beans.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<beans xmlns=\"http://www.springframework.org/schema/beans\">\n"
                        + "  <bean id=\"renamedHandler\" class=\"com.acme.order.SubmitOrderHandler\"/>\n"
                        + "  <bean id=\"browseHandler\" class=\"com.acme.order.SubmitOrderHandler\"/>\n"
                        + "</beans>\n");
        IndexingManifest refreshed = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        // The core rebuilds in full when a spring-beans file is modified (it is not an incremental-safe edit),
        // so this pins that path; the entrypoint-xml link pass re-runs over every artifact on either path.
        assertThat(refreshed.diagnostics()).filteredOn(d -> d.code().equals("index.incremental_fallback"))
                .singleElement().satisfies(d -> assertThat(d.details())
                        .containsEntry("reason", "unsafe_owned_file_modified").containsEntry("modified", 1));
        assertThat(links().filter(l -> l.sourceId().equals(SUBMIT))).isEmpty();
        assertThat(refreshed.diagnostics())
                .filteredOn(d -> d.code().equals("entrypoint.profile.handler_ref_unresolved"))
                .flatExtracting(Diagnostic::affectedArtifactIds).containsExactlyInAnyOrder(SUBMIT, LOST);
        assertThat(links().filter(l -> l.sourceId().equals(BROWSE)
                && l.type().equals("entrypoint.profile.handler_bean"))).singleElement()
                .satisfies(l -> assertThat(l.fields()).containsEntry("className", "com.acme.order.SubmitOrderHandler"));
    }

    @Test
    void aBeanIdDeclaredInTwoFilesIsAWarnOnTheRoute() throws Exception {
        // The core keeps one artifact per bean id (the first by source location, beans.xml) and counts the
        // other declaration; the route still links through the kept one, and the pick is a WARN, not silent.
        write("src/main/resources/more-beans.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<beans xmlns=\"http://www.springframework.org/schema/beans\">\n"
                        + "  <bean id=\"orderHandler\" class=\"com.acme.order.BrowseOrdersHandler\"/>\n"
                        + "</beans>\n");
        IndexingManifest refreshed = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        assertThat(targets(SUBMIT, "entrypoint.profile.handled_by")).containsExactly(SUBMIT_METHOD);
        assertThat(refreshed.diagnostics())
                .filteredOn(d -> d.code().equals("entrypoint.profile.handler_bean_ambiguous"))
                .singleElement().satisfies(d -> {
                    assertThat(d.affectedArtifactIds()).containsExactly(SUBMIT);
                    assertThat(d.details()).containsEntry("candidateBeanIds", List.of("spring.bean:orderHandler"))
                            .containsEntry("duplicateDeclarations", Map.of("spring.bean:orderHandler", 2));
                });
    }

    @Test
    void anXmlBeanAndAnAnnotatedBeanOfOneNameLinkThroughTheStoredOne() throws Exception {
        // Both mint spring.bean:shipHandler. The stored survivor is the least source location (the annotated
        // class under src/main/java sorts before src/main/resources); the route must link through that same one.
        // The annotated bean also arrives first here, so this pins agreement with the store end to end; the
        // unit test aRawDuplicateIdKeepsTheLeastSourceLocationAndIsAWarn separates least location from arrival.
        write("src/main/java/com/acme/order/OtherShipHandler.java",
                "package com.acme.order;\n"
                        + "public class OtherShipHandler {\n"
                        + "  public String ship(String orderId) { return orderId; }\n"
                        + "}\n");
        write("src/main/resources/ship-beans.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<beans xmlns=\"http://www.springframework.org/schema/beans\">\n"
                        + "  <bean id=\"shipHandler\" class=\"com.acme.order.OtherShipHandler\"/>\n"
                        + "</beans>\n");
        IndexingManifest refreshed = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        var stored = StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .filter(a -> a.id().equals("spring.bean:shipHandler")).findFirst().orElseThrow();
        assertThat(stored.sourceLocation()).startsWith("src/main/java/");
        assertThat(targets(SHIP, "entrypoint.profile.handled_by"))
                .containsExactly("java.method:com.acme.order.ShipOrderHandler#ship(String)");
        assertThat(refreshed.diagnostics())
                .filteredOn(d -> d.code().equals("entrypoint.profile.handler_bean_ambiguous"))
                .singleElement().satisfies(d -> {
                    assertThat(d.affectedArtifactIds()).containsExactly(SHIP);
                    assertThat(d.details()).containsEntry("duplicateDeclarations", Map.of("spring.bean:shipHandler", 2));
                });
    }

    @Test
    void everyEmittedEntrypointXmlLinkIsStored() {
        IndexingManifest manifest = new IndexingManifestStore().load(IndexingCoordinator.manifestPath(projectRoot))
                .orElseThrow();
        PluginStatus status = manifest.pluginStatuses().stream()
                .filter(st -> st.pluginId().equals("entrypoint-xml")).findFirst().orElseThrow();

        assertThat(status.linkCount()).isEqualTo(5)
                .isEqualTo((int) links().filter(l -> l.producer().equals("entrypoint-xml")).count());
    }
}
