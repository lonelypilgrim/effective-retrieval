package io.effective.retrieval.tests.web;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;

/**
 * Feature 150 — shared harness for the cross-plugin web.xml / spring.endpoint integration tests. Writes a
 * genuinely multi-framework fixture (web.xml servlet/filter/listener/mapping declarations + an indexed
 * DispatcherServlet class; a @RestController → service → JPA entity → table chain; a struts.xml action),
 * indexes it through the REAL {@link IndexingCoordinator} + the full ServiceLoader plugin set, and exposes a
 * {@link RetrievalService} + the persisted {@link GraphSnapshot}.
 */
final class WebXmlFixtureHarness {

    private WebXmlFixtureHarness() {
    }

    record Loaded(RetrievalService service, GraphSnapshot snapshot, Path projectRoot) {
    }

    static Loaded loadInto(Path projectRoot) throws IOException {
        writeFixture(projectRoot);
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class)
                .stream().map(ServiceLoader.Provider::get).toList();
        IndexingCoordinator coordinator = new IndexingCoordinator(search, graphStore, manifestStore, plugins);
        coordinator.index(projectRoot);

        ArtifactStructureService structureService = new ArtifactStructureService(
                StructureProviderRegistry.fromServiceLoader());
        RetrievalService service = new RetrievalService(coordinator, search, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot)
                .withStructureService(structureService);
        service.loadStoredIndex(projectRoot);
        GraphSnapshot snapshot = graphStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        return new Loaded(service, snapshot, projectRoot);
    }

    static void writeFixture(Path projectRoot) throws IOException {
        // --- web.xml lane: servlet/filter/listener/mapping + an INDEXED DispatcherServlet class ---
        write(projectRoot, "src/main/webapp/WEB-INF/web.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<web-app xmlns=\"https://jakarta.ee/xml/ns/jakartaee\" version=\"6.0\">\n"
                        + "  <listener>\n    <listener-class>com.acme.web.BootListener</listener-class>\n  </listener>\n"
                        + "  <filter>\n    <filter-name>encoding</filter-name>\n"
                        + "    <filter-class>com.acme.web.EncodingFilter</filter-class>\n  </filter>\n"
                        + "  <filter-mapping>\n    <filter-name>encoding</filter-name>\n"
                        + "    <url-pattern>/*</url-pattern>\n  </filter-mapping>\n"
                        + "  <servlet>\n    <servlet-name>dispatcher</servlet-name>\n"
                        + "    <servlet-class>com.acme.web.DispatcherServlet</servlet-class>\n  </servlet>\n"
                        + "  <servlet-mapping>\n    <servlet-name>dispatcher</servlet-name>\n"
                        + "    <url-pattern>/app/*</url-pattern>\n  </servlet-mapping>\n"
                        + "</web-app>\n");
        // DispatcherServlet source is indexed (so web.handled_by resolves EXACT). The filter/listener
        // classes are intentionally NOT created (external → unresolved INFO).
        write(projectRoot, "src/main/java/com/acme/web/DispatcherServlet.java",
                "package com.acme.web;\nimport jakarta.servlet.http.HttpServlet;\n"
                        + "public class DispatcherServlet extends HttpServlet {\n  public void service() {}\n}\n");

        // --- spring.endpoint lane: @RestController → service → JPA entity/table ---
        write(projectRoot, "src/main/java/com/acme/PatientController.java",
                "package com.acme;\n"
                        + "import org.springframework.web.bind.annotation.*;\n"
                        + "@RestController\n@RequestMapping(\"/patient\")\n"
                        + "public class PatientController {\n"
                        + "  private final PatientService service = new PatientService();\n"
                        + "  @PostMapping(\"/{id}\")\n"
                        + "  public String save(String id) { return service.save(id); }\n"
                        + "}\n");
        write(projectRoot, "src/main/java/com/acme/PatientService.java",
                "package com.acme;\nimport org.springframework.stereotype.Service;\n"
                        + "@Service\npublic class PatientService {\n"
                        + "  private final PatientRepository repository = new PatientRepository();\n"
                        + "  public String save(String id) { return repository.persist(id); }\n}\n");
        // PatientRepository.persist is a MyBatis-mapped method (statement namespace = the repo FQCN); the
        // mapper UPDATEs the patient table, so the data layer is reachable via the mybatis statement→table link.
        write(projectRoot, "src/main/java/com/acme/PatientRepository.java",
                "package com.acme;\nimport org.springframework.stereotype.Repository;\n"
                        + "@Repository\npublic class PatientRepository {\n"
                        + "  public String persist(String id) { return id; }\n}\n");
        write(projectRoot, "src/main/resources/mappers/PatientMapper.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\""
                        + " \"http://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n"
                        + "<mapper namespace=\"com.acme.PatientRepository\">\n"
                        + "  <update id=\"persist\">\n    UPDATE patient SET name = #{id} WHERE id = #{id}\n  </update>\n"
                        + "</mapper>\n");
        write(projectRoot, "db/changelog.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<databaseChangeLog\n"
                + "    xmlns=\"http://www.liquibase.org/xml/ns/dbchangelog\"\n"
                + "    xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n"
                + "    xsi:schemaLocation=\"http://www.liquibase.org/xml/ns/dbchangelog\n"
                + "        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd\">\n"
                + "  <changeSet id=\"1\" author=\"alice\">\n"
                + "    <createTable tableName=\"patient\"><column name=\"id\" type=\"int\"/></createTable>\n"
                + "  </changeSet>\n</databaseChangeLog>\n");

        // --- struts.xml lane: an action (additive entrypoints regression guard, fixture-only) ---
        write(projectRoot, "src/main/resources/struts.xml",
                "<?xml version=\"1.0\"?>\n"
                        + "<!DOCTYPE struts PUBLIC \"-//Apache Software Foundation//DTD Struts Configuration 2.0//EN\""
                        + " \"http://struts.apache.org/dtds/struts-2.0.dtd\">\n"
                        + "<struts>\n  <package name=\"default\" namespace=\"/\" extends=\"struts-default\">\n"
                        + "    <action name=\"hello\" class=\"com.acme.HelloAction\">\n"
                        + "      <result>/hello.jsp</result>\n    </action>\n  </package>\n</struts>\n");
    }

    private static void write(Path projectRoot, String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
