package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ArchitectureAnchor;
import io.effective.retrieval.mcp.tools.GetArchitectureTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 111 (SC-001/SC-004, TQ-006) — drives the REAL {@link IndexingCoordinator} + the ServiceLoader
 * plugin set over a hand-authored enterprise-shaped fixture (Spring controller entrypoint, a Liquibase
 * changeset creating a table, a JPA entity mapping to it, and a JUnit test linking to production), then
 * invokes {@code get_architecture} over the REAL persisted snapshot + manifest. Asserts the EXACT
 * architecture facts: the entrypoint anchor, the persistence anchor with its EXACT entity/changeset counts,
 * a non-zero tests {@code coverageRatio}, and MCP↔CLI/service parity through the one shared service.
 */
class ArchitectureOverviewRuntimeTest {

    @TempDir
    Path projectRoot;

    private List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
    }

    private void index() {
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins()).index(projectRoot);
    }

    private void writeFixture() throws Exception {
        // Spring controller entrypoint (role.controller via spring-beans / java-source role assignment).
        write("src/main/java/com/acme/OrderController.java",
                "package com.acme;\n"
                        + "import org.springframework.web.bind.annotation.RestController;\n"
                        + "import org.springframework.web.bind.annotation.GetMapping;\n"
                        + "@RestController\npublic class OrderController {\n"
                        + "  private final OrderService service = new OrderService();\n"
                        + "  @GetMapping(\"/orders\") public String list() { return service.all(); }\n}\n");
        write("src/main/java/com/acme/OrderService.java",
                "package com.acme;\npublic class OrderService {\n"
                        + "  public String all() { return \"\"; }\n}\n");
        // JPA entity mapping to the orders table.
        write("src/main/java/com/acme/Order.java",
                "package com.acme;\n"
                        + "import javax.persistence.Entity;\nimport javax.persistence.Table;\n"
                        + "@Entity\n@Table(name = \"orders\")\npublic class Order {\n"
                        + "  private Long id;\n}\n");
        // Liquibase changeset creating the orders table.
        write("db/changelog.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<databaseChangeLog\n"
                + "    xmlns=\"http://www.liquibase.org/xml/ns/dbchangelog\"\n"
                + "    xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n"
                + "    xsi:schemaLocation=\"http://www.liquibase.org/xml/ns/dbchangelog\n"
                + "        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd\">\n"
                + "  <changeSet id=\"1\" author=\"alice\">\n"
                + "    <createTable tableName=\"orders\"><column name=\"id\" type=\"int\"/></createTable>\n"
                + "  </changeSet>\n</databaseChangeLog>\n");
        // A convention-named JUnit test that links to production (testAll -> all -> EXACT tests link).
        write("src/test/java/com/acme/OrderServiceTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class OrderServiceTest {\n  @Test void testAll() {}\n}\n");
    }

    // Exact, deterministic golden constants for THIS fixture, indexed through the real coordinator +
    // ServiceLoader plugin set (java-source, spring-beans, jpa-hibernate, liquibase, tests-junit, ...).
    private static final String ORDERS_TABLE =
            "db.table:catalog=@missing;schema=@missing;table=u:ORDERS";

    @Test
    void getArchitectureOverTheRealCoordinatorReportsExactArchitectureFacts() throws Exception {
        writeFixture();
        index();

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);
        ArchitectureOverview overview = service.getArchitecture();

        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_OK);

        // EXACT totals (uncapped headline numbers).
        // Feature 150: the @RestController's @GetMapping("/orders") handler now ALSO yields one
        // spring.endpoint artifact (+1 artifact, +1 kind, +1 spring.endpoint.handled_by link type, +1
        // role.entry, +1 graph link to the handler java.method).
        // Feature 349: this fixture has NO pom and NO settings file, so before the always-scan it
        // reached the terminal fallback — a single `src/main/java` root — and
        // `src/test/java/com/acme/OrderServiceTest.java` was INVISIBLE. The complement now resolves
        // `src/test/java`, so the test class and its method are indexed: +2 artifacts and +2 links.
        // Purely additive; nothing counted before has gone away. `distinctRoots` stays 1 — it counts
        // module roots, not source-root kinds, which was verified by measurement after an earlier
        // draft of this comment guessed it would become 2.
        assertThat(overview.totals().artifactCount()).isEqualTo(15L);
        // Feature 492 (T051, R10 expected drift): +1 references_type link by default.
        assertThat(overview.totals().graphLinkCount()).isEqualTo(14L);
        assertThat(overview.totals().distinctKinds()).isEqualTo(9);
        assertThat(overview.totals().distinctLinkTypes()).isEqualTo(9); // feature 492: + references_type
        assertThat(overview.totals().distinctRoles()).isEqualTo(4);
        // Feature 116: the @RestController java.class now ALSO carries role.controller (framework-pattern
        // classification of the type artifact), so role.unknown drops 9→8 and role.controller rises 1→2.
        assertThat(overview.totals().distinctRoots()).isEqualTo(1);

        // EXACT top-N kinds (count desc, name asc) — pre-materialized from the manifest's kindCounts.
        // Feature 349: java.class 3→4 and java.method 2→3 are the newly visible OrderServiceTest and
        // its method. `liquibase.changeset` is unchanged at 1, which matters: the complement
        // deliberately does NOT publish resource roots, so liquibase keeps its whole-tree default and
        // still finds `db/changelog.xml` outside `src/main/resources`.
        assertThat(overview.kinds().entries()).containsExactly(
                new KindCount("java.class", 4),
                new KindCount("java.method", 3),
                new KindCount("java.field", 2),
                new KindCount("db.table", 1),
                new KindCount("jpa.entity", 1),
                new KindCount("liquibase.changeset", 1),
                new KindCount("spring.bean", 1),
                new KindCount("spring.endpoint", 1),
                new KindCount("test.junit.method", 1));

        // EXACT roles (role.unknown counted for unroled artifacts). Feature 150: the spring.endpoint
        // carries role.entry. Feature 157 (D5/FR-005): the order-independent dedup now keeps the MIN
        // sourceLocation occurrence as the canonical survivor of a duplicate id; for the duplicated id
        // in this fixture the surviving occurrence classifies as role.unknown rather than role.data_store
        // (a deterministic consequence of the canonical-survivor rule — the waiver permits this
        // full-rebuild-path change), so role.unknown is 9 and role.data_store is 1.
        // Feature 349: role.unknown 9→11 — the two newly visible OrderServiceTest artifacts carry
        // no framework role, which is correct for a plain JUnit class and its method.
        assertThat(overview.roles().entries()).containsExactly(
                new KindCount("role.unknown", 11),
                new KindCount("role.controller", 2),
                new KindCount("role.data_store", 1),
                new KindCount("role.entry", 1));

        // EXACT entrypoint anchors: the @RestController java.class + the scanned spring.bean (both
        // role.controller, feature 116 + stereotype scan) AND the feature-150 spring.endpoint (role.entry).
        assertThat(overview.entrypoints().anchors()).hasSize(3);
        List<String> entrypointIds = overview.entrypoints().anchors().stream()
                .map(ArchitectureAnchor::id).toList();
        assertThat(entrypointIds).containsExactlyInAnyOrder(
                "java.class:com.acme.OrderController", "spring.bean:orderController",
                "spring.endpoint:com.acme.OrderController#list()");

        // EXACT persistence anchor: the orders table with its EXACT entity (maps_to) + changeset counts.
        assertThat(overview.persistence().anchors()).hasSize(1);
        ArchitectureAnchor table = overview.persistence().anchors().get(0);
        assertThat(table.id()).isEqualTo(ORDERS_TABLE);
        assertThat(table.entityCount()).isEqualTo(1);
        assertThat(table.changesetCount()).isEqualTo(1);
        assertThat(table.degree()).isEqualTo(2L);

        // EXACT top-degree hub: the controller class has the highest structural degree.
        assertThat(overview.topDegree().anchors().get(0).id())
                .isEqualTo("java.class:com.acme.OrderController");
        // Feature 492: references_type is on by default, so the controller's link to the service it names adds one.
        assertThat(overview.topDegree().anchors().get(0).degree()).isEqualTo(5L);

        // EXACT tests summary: the convention-named test links to production → non-zero ratio.
        assertThat(overview.tests().testMethodCount()).isEqualTo(1L);
        assertThat(overview.tests().linkedTestCount()).isEqualTo(1L);
        // Feature 207 (I-3): graphLinkedTestRatio is primary; coverageRatio is the deprecated alias (same value).
        assertThat(overview.tests().graphLinkedTestRatio()).isEqualTo(1.0);
        assertThat(overview.tests().coverageRatio()).isEqualTo(1.0);

        // No security plugin domain in the fixture → empty section (no fabrication, no error).
        assertThat(overview.security().anchors()).isEmpty();

        // The cluster section is the not-indexed note (clustering is opt-out by default).
        assertThat(overview.clusters().note()).isEqualTo(ArchitectureOverview.CLUSTERING_NOT_INDEXED);

        // Parity: the MCP tool payload (built from the SAME overview) carries the same status + totals.
        Map<String, Object> payload = GetArchitectureTool.toPayload(overview);
        assertThat(payload.get("status")).isEqualTo("ok");
        @SuppressWarnings("unchecked")
        Map<String, Object> totals = (Map<String, Object>) payload.get("totals");
        assertThat(totals.get("artifactCount")).isEqualTo(15L);
        assertThat(totals.get("distinctKinds")).isEqualTo(9);
    }

    @Test
    void overviewIsDeterministicAcrossAReindexAndReload() throws Exception {
        writeFixture();
        index();
        RetrievalService first = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        first.loadStoredIndex(projectRoot);
        ArchitectureOverview a = first.getArchitecture();

        // Re-index the SAME fixture and read again through a fresh service.
        index();
        RetrievalService second = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        second.loadStoredIndex(projectRoot);
        ArchitectureOverview b = second.getArchitecture();

        // The generationId differs across re-index runs; the rest of the overview is identical.
        assertThat(b.totals()).isEqualTo(a.totals());
        assertThat(b.kinds()).isEqualTo(a.kinds());
        assertThat(b.roles()).isEqualTo(a.roles());
        assertThat(b.entrypoints()).isEqualTo(a.entrypoints());
        assertThat(b.persistence()).isEqualTo(a.persistence());
        assertThat(b.topDegree()).isEqualTo(a.topDegree());
        assertThat(b.tests()).isEqualTo(a.tests());
    }

    @Test
    void notIndexedProjectReturnsTheNotIndexedEnvelopeThroughTheRealService() {
        // No fixture written, no index run → the service resolves no snapshot → not-indexed (never throws).
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);
        ArchitectureOverview overview = service.getArchitecture();

        assertThat(overview.status()).isEqualTo(ArchitectureOverview.STATUS_NOT_INDEXED);
        assertThat(overview.totals().artifactCount()).isZero();
        Map<String, Object> payload = GetArchitectureTool.toPayload(overview);
        assertThat(payload.get("status")).isEqualTo("architecture.not_indexed");
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
