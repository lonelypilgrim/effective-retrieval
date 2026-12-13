package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.entrypointxml.EntrypointXmlRetrievalPlugin;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.spring.SpringBeansRetrievalPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 511 (SC-001, US1/US2) — end to end through the real IndexingCoordinator with java-source,
 * spring-beans and entrypoint-xml, then the real search service. A route that names its handler without a
 * method is returned when the agent searches for that handler: a Java class by its simple or qualified
 * name, a Spring bean by its id. A full-handler route is still returned for its class. The route names
 * deliberately share no token with their handlers ({@code browseCatalog} vs {@code OrderEvents}), so only
 * the handler value in the route's text can match. Synthetic {@code com.acme} only.
 */
class XmlHandlerSearchTextRuntimeTest {

    static final String SUBMIT = "entrypoint.profile:config/routes.xml#submitPurchase";
    static final String BROWSE = "entrypoint.profile:config/routes.xml#browseCatalog";
    static final String DISPATCH = "entrypoint.profile:config/routes.xml#dispatchShipment";

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    static void write(Path root, String relativePath, String content) throws Exception {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    /** Two handler classes, one XML bean, and three routes: full, class-only Java class, class-only bean id. */
    static void writeFixture(Path root) throws Exception {
        write(root, "src/main/java/com/acme/order/OrderEvents.java",
                "package com.acme.order;\n"
                        + "public class OrderEvents {\n"
                        + "  public String submit(String id) { return id; }\n"
                        + "}\n");
        write(root, "src/main/java/com/acme/order/SubmitOrderHandler.java",
                "package com.acme.order;\n"
                        + "public class SubmitOrderHandler {\n"
                        + "  public String handle(String id) { return id; }\n"
                        + "}\n");
        write(root, "src/main/resources/beans.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<beans xmlns=\"http://www.springframework.org/schema/beans\">\n"
                        + "  <bean id=\"orderHandler\" class=\"com.acme.order.SubmitOrderHandler\"/>\n"
                        + "</beans>\n");
        write(root, "config/routes.xml",
                "<routes>\n"
                        + "  <route name=\"submitPurchase\" handler=\"com.acme.order.OrderEvents\""
                        + " method=\"submit\"/>\n"
                        + "  <route name=\"browseCatalog\" handler=\"com.acme.order.OrderEvents\"/>\n"
                        + "  <route name=\"dispatchShipment\" handler=\"orderHandler\"/>\n"
                        + "</routes>\n");
        write(root, "retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - files: [\"**/routes.xml\"]\n"
                        + "        element: route\n"
                        + "        idAttributes: [name]\n"
                        + "        handler:\n"
                        + "          classAttribute: handler\n"
                        + "          methodAttribute: method\n");
    }

    static List<RetrievalPlugin> plugins() {
        return List.of(new JavaSourceRetrievalPlugin(), new SpringBeansRetrievalPlugin(),
                new EntrypointXmlRetrievalPlugin());
    }

    @BeforeEach
    void indexTheFixture() throws Exception {
        writeFixture(projectRoot);
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(), new IndexingManifestStore(),
                plugins()).index(projectRoot);
        service = RetrievalRuntimeFactory.withPlugins(plugins()).create(projectRoot);
        service.loadStoredIndex(projectRoot);
    }

    private List<String> found(String query) {
        return service.searchArtifacts(query, null, null, RetrievalControls.defaults()).stream()
                .map(RankedResult::artifactId).toList();
    }

    @Test
    void aClassOnlyRouteIsFoundByItsHandlersSimpleName() {
        assertThat(found("OrderEvents")).contains(BROWSE, SUBMIT);
    }

    @Test
    void aClassOnlyRouteIsFoundByItsHandlersQualifiedName() {
        assertThat(found("com.acme.order.OrderEvents")).contains(BROWSE);
    }

    @Test
    void aBeanIdRouteWithoutAMethodIsFoundByTheBeanId() {
        assertThat(found("orderHandler")).contains(DISPATCH);
    }

    @Test
    void aFullHandlerRouteIsStillFoundByItsMethod() {
        assertThat(found("submit")).contains(SUBMIT).doesNotContain(BROWSE, DISPATCH);
    }

    @Test
    void theStoredSummariesNameTheHandler() {
        assertThat(service.getArtifact(BROWSE)).map(Artifact::summary)
                .contains("XML-config entrypoint browseCatalog → com.acme.order.OrderEvents");
        assertThat(service.getArtifact(DISPATCH)).map(Artifact::summary)
                .contains("XML-config entrypoint dispatchShipment → orderHandler");
        assertThat(service.getArtifact(SUBMIT)).map(Artifact::summary)
                .contains("XML-config entrypoint submitPurchase → com.acme.order.OrderEvents#submit");
    }
}
