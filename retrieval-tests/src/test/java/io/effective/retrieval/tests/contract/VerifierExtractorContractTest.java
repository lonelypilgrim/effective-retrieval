package io.effective.retrieval.tests.contract;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VerifierExtractorContractTest {
    private static final String TABLE_ORDERS = "db.table:catalog=@missing;schema=@missing;table=u:ORDERS";
    private static final String CHANGESET = "liquibase.changeset:alice:1:db/changelog.xml";
    private static final String ORDER_ENTITY = "jpa.entity:com.acme.Order";
    private static final String ORDER_CLASS = "java.class:com.acme.Order";
    private static final String ORDER_CONTROLLER_CLASS = "java.class:com.acme.OrderController";
    private static final String ORDER_CONTROLLER_LIST = "java.method:com.acme.OrderController#list()";
    private static final String ORDER_SERVICE_BEAN = "spring.bean:orderService";
    private static final String ORDER_SERVICE_CLASS = "java.class:com.acme.OrderService";
    private static final String ORDER_SERVICE_ALL = "java.method:com.acme.OrderService#all()";
    private static final String TIMEOUT_PROPERTY = "config.property:app.timeout.seconds";
    private static final String ORDER_SERVICE_TEST = "test.junit.method:com.acme.OrderServiceTest#testAll";

    @TempDir
    static Path projectRoot;

    private static GraphFactVerifier verifier;
    private static String graphGenerationId;

    @BeforeAll
    static void indexCrossPluginFixtureOnce() throws Exception {
        List<RetrievalPlugin> plugins = ContractFixture.plugins();
        GraphSnapshot snapshot = ContractFixture.indexCrossPluginFixture(projectRoot, plugins);
        verifier = GraphFactVerifier.of(snapshot);
        graphGenerationId = snapshot.graphGenerationId();
    }

    @Test
    void emitsSourceAnchoredArtifactsAcrossTheCrossPluginFixture() {
        verifier.assertArtifact("canonical ORDERS table keeps liquibase source anchor",
                GraphFactVerifier.artifact(TABLE_ORDERS)
                        .kind("db.table")
                        .confidence(Confidence.EXACT)
                        .evidence("db/changelog.xml", 8, 8));
        verifier.assertArtifact("liquibase changeset ID includes author id and file",
                GraphFactVerifier.artifact(CHANGESET)
                        .kind("liquibase.changeset")
                        .producer("liquibase")
                        .generationId("artifacts-1")
                        .confidence(Confidence.EXACT)
                        .evidence("db/changelog.xml", 7, 7));
        verifier.assertArtifact("java source emits annotated Order class",
                GraphFactVerifier.artifact(ORDER_CLASS)
                        .kind("java.class")
                        .producer("java-source")
                        .generationId("artifacts-1")
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/java/com/acme/Order.java", 4, 8));
        verifier.assertArtifact("java source emits service method",
                GraphFactVerifier.artifact(ORDER_SERVICE_ALL)
                        .kind("java.method")
                        .producer("java-source")
                        .generationId("artifacts-1")
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/java/com/acme/OrderService.java", 5, 5));
        verifier.assertArtifact("properties plugin emits dotted key",
                GraphFactVerifier.artifact(TIMEOUT_PROPERTY)
                        .kind("config.property")
                        .producer("properties")
                        .generationId("artifacts-1")
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/resources/application.properties", 2, 2));
        verifier.assertArtifact("spring annotation emits service bean",
                GraphFactVerifier.artifact(ORDER_SERVICE_BEAN)
                        .kind("spring.bean")
                        .producer("spring-beans")
                        .generationId(graphGenerationId)
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/java/com/acme/OrderService.java", 3, 3));
        verifier.assertArtifact("jpa annotation emits entity artifact",
                GraphFactVerifier.artifact(ORDER_ENTITY)
                        .kind("jpa.entity")
                        .producer("jpa-hibernate")
                        .generationId(graphGenerationId)
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/java/com/acme/Order.java", 4, 4));
        verifier.assertArtifact("junit plugin emits method test artifact",
                GraphFactVerifier.artifact(ORDER_SERVICE_TEST)
                        .kind("test.junit.method")
                        .producer("tests-junit")
                        .generationId("artifacts-1")
                        .confidence(Confidence.EXACT)
                        .evidence("src/test/java/com/acme/OrderServiceTest.java", 4, 4));
    }

    @Test
    void emitsSourceAnchoredLinksWithCanonicalDirections() {
        verifier.assertLink("changeset creates canonical ORDERS table",
                GraphFactVerifier.link(CHANGESET, TABLE_ORDERS, "changeset.creates_table")
                        .producer("liquibase")
                        .generationId("artifacts-1")
                        .confidence(Confidence.EXACT)
                        .evidence("db/changelog.xml", 8, 8));
        verifier.assertLink("spring service bean configures service class",
                GraphFactVerifier.link(ORDER_SERVICE_BEAN, ORDER_SERVICE_CLASS, "configured_as")
                        .producer("spring-beans")
                        .generationId(graphGenerationId)
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/java/com/acme/OrderService.java", 3, 3));
        verifier.assertLink("spring controller bean configures controller class",
                GraphFactVerifier.link("spring.bean:orderController", ORDER_CONTROLLER_CLASS, "configured_as")
                        .producer("spring-beans")
                        .generationId(graphGenerationId)
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/java/com/acme/OrderController.java", 4, 4));
        verifier.assertLink("jpa entity maps to canonical ORDERS table",
                GraphFactVerifier.link(ORDER_ENTITY, TABLE_ORDERS, "maps_to")
                        .producer("jpa-hibernate")
                        .generationId(graphGenerationId)
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/java/com/acme/Order.java", 4, 4));
        verifier.assertLink("junit method covers service method",
                GraphFactVerifier.link(ORDER_SERVICE_TEST, ORDER_SERVICE_ALL, "tests")
                        .producer("tests-junit")
                        .generationId("artifacts-1")
                        .confidence(Confidence.EXACT)
                        .evidence("src/test/java/com/acme/OrderServiceTest.java", 4, 4));
        verifier.assertLink("java service class declares service method",
                GraphFactVerifier.link(ORDER_SERVICE_CLASS, ORDER_SERVICE_ALL, "declares")
                        .producer("java-source")
                        .generationId("graph-1")
                        .confidence(Confidence.EXACT)
                        .evidence("src/main/java/com/acme/OrderService.java", 5, 5));
        verifier.assertLink("java controller method calls service method",
                GraphFactVerifier.link(ORDER_CONTROLLER_LIST, ORDER_SERVICE_ALL, "calls")
                        .producer("java-source")
                        .generationId(graphGenerationId)
                        .confidence(Confidence.INFERRED)
                        .evidence("src/main/java/com/acme/OrderController.java", 7, 7));
        verifier.assertLink("java controller field instantiation calls service class",
                GraphFactVerifier.link(ORDER_CONTROLLER_CLASS, ORDER_SERVICE_CLASS, "calls")
                        .producer("java-source")
                        .generationId(graphGenerationId)
                        .confidence(Confidence.HEURISTIC)
                        .evidence("src/main/java/com/acme/OrderController.java", 6, 6));
    }

    @Test
    void rejectsForbiddenLegacyIdsAndReverseLinks() {
        verifier.assertNoArtifact("legacy db.table simple ID must not be materialized", "db.table:ORDERS");
        verifier.assertNoArtifact("property prefix must not become a separate config property", "config.property:app.timeout");
        verifier.assertNoArtifact("spring bean IDs are lower camel case", "spring.bean:OrderService");

        verifier.assertNoLink("changeset creates table is forward only", TABLE_ORDERS, CHANGESET,
                "changeset.creates_table");
        verifier.assertNoLink("configured_as is bean to class, not class to bean", ORDER_SERVICE_CLASS,
                ORDER_SERVICE_BEAN, "configured_as");
        verifier.assertNoLink("maps_to is entity to table, not table to entity", TABLE_ORDERS, ORDER_ENTITY,
                "maps_to");
        verifier.assertNoLink("tests link is test to production, not production to test", ORDER_SERVICE_ALL,
                ORDER_SERVICE_TEST, "tests");
        verifier.assertNoLink("calls link is caller to callee, not callee to caller", ORDER_SERVICE_ALL,
                ORDER_CONTROLLER_LIST, "calls");
    }
}
