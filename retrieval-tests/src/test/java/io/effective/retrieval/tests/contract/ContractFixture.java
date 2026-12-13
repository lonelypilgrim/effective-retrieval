package io.effective.retrieval.tests.contract;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.plugin.ServiceLoaderPluginCatalog;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;

/**
 * Feature 130 (US3): shared harness that indexes ONE cross-plugin fixture spanning Java, Spring,
 * JPA/Hibernate, Liquibase, properties, and tests through the REAL {@link IndexingCoordinator} +
 * the full ServiceLoader plugin set, then exposes the persisted {@link GraphSnapshot} plus a
 * {@link SchemaRegistry} populated from every discovered plugin's descriptor. The contract suite and
 * the cross-plugin golden test both build on it so all families assert against one shared shape.
 */
final class ContractFixture {

    private ContractFixture() {
    }

    /** The ServiceLoader-discovered plugins (the same set the production runtime loads). */
    static List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
    }

    /** A SchemaRegistry populated with every discovered plugin's declared kinds + link types. */
    static SchemaRegistry registryFromPlugins(List<RetrievalPlugin> plugins) {
        SchemaRegistry registry = new SchemaRegistry();
        List<PluginDescriptor> descriptors = plugins.stream().map(RetrievalPlugin::descriptor).toList();
        new ServiceLoaderPluginCatalog(registry).validate(descriptors);
        return registry;
    }

    /** Write the cross-plugin fixture, index it, and return the persisted snapshot. */
    static GraphSnapshot indexCrossPluginFixture(Path projectRoot, List<RetrievalPlugin> plugins) throws Exception {
        writeFixture(projectRoot);
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    /**
     * A minimal but genuinely multi-framework project: a Spring @RestController + a plain service
     * (Java methods/classes + spring.bean), a JPA @Entity mapped to a table (jpa.entity + db.table),
     * a Liquibase changelog creating the same table (liquibase.changeset), a .properties file
     * (config.property), and a convention-named JUnit test (test.junit.method).
     */
    static void writeFixture(Path projectRoot) throws Exception {
        write(projectRoot, "src/main/java/com/acme/OrderController.java",
                "package com.acme;\n"
                        + "import org.springframework.web.bind.annotation.RestController;\n"
                        + "import org.springframework.web.bind.annotation.GetMapping;\n"
                        + "@RestController\npublic class OrderController {\n"
                        + "  private final OrderService service = new OrderService();\n"
                        + "  @GetMapping(\"/orders\") public String list() { return service.all(); }\n}\n");
        write(projectRoot, "src/main/java/com/acme/OrderService.java",
                "package com.acme;\nimport org.springframework.stereotype.Service;\n"
                        + "@Service\npublic class OrderService {\n"
                        + "  public String all() { return \"\"; }\n}\n");
        write(projectRoot, "src/main/java/com/acme/Order.java",
                "package com.acme;\n"
                        + "import jakarta.persistence.Entity;\nimport jakarta.persistence.Table;\n"
                        + "@Entity\n@Table(name = \"orders\")\npublic class Order {\n"
                        + "  private Long id;\n}\n");
        write(projectRoot, "db/changelog.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<databaseChangeLog\n"
                + "    xmlns=\"http://www.liquibase.org/xml/ns/dbchangelog\"\n"
                + "    xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n"
                + "    xsi:schemaLocation=\"http://www.liquibase.org/xml/ns/dbchangelog\n"
                + "        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd\">\n"
                + "  <changeSet id=\"1\" author=\"alice\">\n"
                + "    <createTable tableName=\"orders\"><column name=\"id\" type=\"int\"/></createTable>\n"
                + "  </changeSet>\n</databaseChangeLog>\n");
        write(projectRoot, "src/main/resources/application.properties",
                "app.name=orders\napp.timeout.seconds=30\n");
        write(projectRoot, "src/test/java/com/acme/OrderServiceTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class OrderServiceTest {\n  @Test void testAll() {}\n}\n");
    }

    /**
     * Feature 241 end-to-end seam: write a tiny project containing one modern-syntax Java class (sealed +
     * pattern-matching {@code switch} + {@code List.getFirst()} — the constructs that regressed recall) plus
     * a plain legacy class, index it through the REAL coordinator, and return BOTH the persisted snapshot
     * (artifact recall) and the run's manifest (so the {@code java.parse.language-level} INFO diagnostic can
     * be asserted). Distinct from {@link #indexCrossPluginFixture}, which discards the manifest.
     */
    static IndexedRun indexModernSyntaxFixture(Path projectRoot, List<RetrievalPlugin> plugins) throws Exception {
        write(projectRoot, "src/main/java/com/acme/svc/SourceFragmentService.java",
                "package com.acme.svc;\n"
                        + "import java.util.List;\n"
                        + "public sealed class SourceFragmentService permits Nothing {\n"
                        + "  String describe(Object shape) {\n"
                        + "    return switch (shape) {\n"
                        + "      case Integer i -> \"int:\" + i;\n"
                        + "      case String s -> \"str:\" + s;\n"
                        + "      default -> \"other\";\n"
                        + "    };\n"
                        + "  }\n"
                        + "  String first(List<String> xs) { return xs.getFirst(); }\n"
                        + "}\n"
                        + "non-sealed class Nothing extends SourceFragmentService {}\n");
        write(projectRoot, "src/main/java/com/acme/svc/LegacyService.java",
                "package com.acme.svc;\npublic class LegacyService {\n"
                        + "  int add(int a, int b) { return a + b; }\n}\n");
        IndexingManifest manifest = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        return new IndexedRun(snapshot, manifest);
    }

    /** A persisted snapshot paired with the manifest from the same coordinator run. */
    record IndexedRun(GraphSnapshot snapshot, IndexingManifest manifest) {
    }

    private static void write(Path projectRoot, String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
