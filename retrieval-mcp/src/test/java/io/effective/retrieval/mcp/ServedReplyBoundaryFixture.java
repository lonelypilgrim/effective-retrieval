package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

/**
 * Feature 523 (plan D5) — the smallest project on which {@code trace_boundary_flow} serves every reply family its
 * schema describes. The real plugins index real sources: a Spring controller with two routes, a MyBatis mapper with
 * a SELECT and an UPDATE on {@code owners}, a JPA entity mapped to {@code owners}, and a DDL file declaring
 * {@code owners} and {@code audit_log} (which nothing reads, writes or maps). {@link #STEPS} helper calls are one
 * more page than the default trace page (20 rows), so the resolved route pages.
 *
 * <p>Two shapes the real plugins cannot produce here come from a fixture plugin, as in 518's coverage fixture (the
 * JUnit plugin is not on {@code retrieval-mcp}'s test classpath): a {@code spring.endpoint} with no
 * {@code handled_by} link, so its candidate is unresolved, and one JUnit test method with a {@code tests} link to the
 * resolved handler, so the forward trace lists a covering test.
 *
 * <p>A third route ({@link #AUDIT_ROUTE}) reads {@code owners} directly and has {@link #AUDIT_TESTS} test methods
 * linked to its handler, more than one trace page holds. The trace serves them as covering-test hops (HEURISTIC,
 * "covering test (naming-only)": the forward walk finds tests by naming, not from the planted EXACT links). Its tests segment crosses the page boundary, so a continued page carries
 * only covering tests, with no diagnostic: the tests-only page the no-rows branch must admit (523 diff gate, Opus).
 */
final class ServedReplyBoundaryFixture implements AutoCloseable {

    static final String ROUTE = "/owners/{id}";
    static final String ARCHIVE_ROUTE = "/owners/{id}/archive";
    static final String ORPHAN_ROUTE = "/orphans";
    static final String AUDIT_ROUTE = "/owners/{id}/audit";
    static final int AUDIT_TESTS = 25;
    static final String TABLE = "owners";
    static final String EMPTY_TABLE = "audit_log";
    static final int STEPS = 24;

    static final String HANDLER_ID = "java.method:example.web.OwnerController#find(long)";
    static final String AUDIT_HANDLER_ID = "java.method:example.web.OwnerController#audit(long)";
    static final String ENTITY_ID = "jpa.entity:example.domain.Owner";
    static final String ORPHAN_ID = "spring.endpoint:fixture.orphans#GET";
    static final String TEST_ID = "test.junit.method:example.web.OwnerControllerTest#findsOwner()";
    private static final String PRODUCER = "served-reply-523-boundary";
    private static final String TEST_SOURCE = "src/test/java/example/web/OwnerControllerTest.java";
    private static final String AUDIT_TEST_SOURCE = "src/test/java/example/web/OwnerAuditTest.java";

    private final RetrievalService service;
    final McpToolGateway gateway;

    ServedReplyBoundaryFixture(Path root) throws Exception {
        writeProject(root);
        List<RetrievalPlugin> plugins = new ArrayList<>();
        ServiceLoader.load(RetrievalPlugin.class).forEach(plugins::add);
        plugins.add(plugin());
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(plugins);
        service = factory.create(root);
        var status = service.indexProjectForced(root);
        if (!"FRESH".equals(status.freshness())) {
            service.release();
            throw new IllegalStateException("boundary fixture did not index FRESH: " + status);
        }
        gateway = McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), factory);
    }

    private static void writeProject(Path root) throws Exception {
        write(root, "pom.xml", """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>fixture</groupId><artifactId>boundary</artifactId><version>1</version>
                  <dependencies>
                    <dependency><groupId>org.springframework</groupId><artifactId>spring-web</artifactId>
                      <version>6.1.0</version></dependency>
                    <dependency><groupId>org.mybatis</groupId><artifactId>mybatis</artifactId>
                      <version>3.5.16</version></dependency>
                    <dependency><groupId>jakarta.persistence</groupId><artifactId>jakarta.persistence-api</artifactId>
                      <version>3.1.0</version></dependency>
                  </dependencies>
                </project>
                """);
        StringBuilder calls = new StringBuilder();
        StringBuilder steps = new StringBuilder();
        for (int i = 1; i <= STEPS; i++) {
            String name = String.format("step%02d", i);
            calls.append("        steps.").append(name).append("();\n");
            steps.append("    public void ").append(name).append("() {\n    }\n\n");
        }
        write(root, "src/main/java/example/web/OwnerController.java", """
                package example.web;

                import example.domain.Owner;
                import example.persistence.OwnerMapper;
                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.PathVariable;
                import org.springframework.web.bind.annotation.PostMapping;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.RestController;

                @RestController
                @RequestMapping("/owners")
                public class OwnerController {
                    private final OwnerMapper mapper;
                    private final OwnerSteps steps;

                    public OwnerController(OwnerMapper mapper, OwnerSteps steps) {
                        this.mapper = mapper;
                        this.steps = steps;
                    }

                    @GetMapping("/{id}")
                    public Owner find(@PathVariable long id) {
                %s        return mapper.findById(id);
                    }

                    @GetMapping("/{id}/audit")
                    public Owner audit(@PathVariable long id) {
                        return mapper.findById(id);
                    }

                    @PostMapping("/{id}/archive")
                    public void archive(@PathVariable long id) {
                        steps.step01();
                    }
                }
                """.formatted(calls));
        write(root, "src/main/java/example/web/OwnerSteps.java", """
                package example.web;

                public class OwnerSteps {
                %s}
                """.formatted(steps));
        write(root, "src/main/java/example/persistence/OwnerMapper.java", """
                package example.persistence;

                import example.domain.Owner;

                public interface OwnerMapper {
                    Owner findById(long id);

                    void rename(long id, String name);
                }
                """);
        write(root, "src/main/resources/example/persistence/OwnerMapper.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN"
                  "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="example.persistence.OwnerMapper">
                  <select id="findById" resultType="example.domain.Owner">
                    select id, name from owners where id = #{id}
                  </select>
                  <update id="rename">
                    update owners set name = #{name} where id = #{id}
                  </update>
                </mapper>
                """);
        write(root, "src/main/java/example/domain/Owner.java", """
                package example.domain;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Id;
                import jakarta.persistence.Table;

                @Entity
                @Table(name = "owners")
                public class Owner {
                    @Id
                    private long id;
                    private String name;
                }
                """);
        write(root, "db/schema.sql", """
                create table owners (id bigint primary key, name varchar(100));
                create table audit_log (id bigint primary key, note varchar(200));
                """);
        write(root, TEST_SOURCE, """
                package example.web;

                class OwnerControllerTest {
                    void findsOwner() {
                    }
                }
                """);
        write(root, AUDIT_TEST_SOURCE, """
                package example.web;

                class OwnerAuditTest {
                }
                """);
    }

    private static String auditTestId(int i) {
        return String.format("test.junit.method:example.web.OwnerAuditTest#audits%02d()", i);
    }

    private static void write(Path root, String path, String content) throws Exception {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static RetrievalPlugin plugin() {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(PRODUCER, "1", List.of(), List.of(),
                        List.of("spring.endpoint", "test.junit.method"), List.of("tests", "reads"), List.of(),
                        List.of(),
                        List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> {
                    List<Artifact> out = new ArrayList<>();
                    out.add(new Artifact(ORPHAN_ID, "spring.endpoint", "boundary", "orphans", "fixture.orphans#GET",
                                "GET /orphans", "GET /orphans", "src/main/java/example/web/Orphan.java:1",
                                Map.of("urlPatterns", List.of(ORPHAN_ROUTE), "httpMethods", List.of("GET")),
                                PRODUCER, "fixture", List.of(evidence("src/main/java/example/web/Orphan.java"))));
                    out.add(new Artifact(TEST_ID, "test.junit.method", "boundary", "findsOwner",
                                "example.web.OwnerControllerTest#findsOwner()", "findsOwner", "findsOwner",
                                TEST_SOURCE + ":4", Map.of(), PRODUCER, "fixture", List.of(evidence(TEST_SOURCE))));
                    for (int i = 1; i <= AUDIT_TESTS; i++) {
                        String name = String.format("audits%02d", i);
                        out.add(new Artifact(auditTestId(i), "test.junit.method", "boundary", name,
                                "example.web.OwnerAuditTest#" + name + "()", name, name, AUDIT_TEST_SOURCE + ":3",
                                Map.of(), PRODUCER, "fixture", List.of(evidence(AUDIT_TEST_SOURCE))));
                    }
                    return out;
                });
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(context -> {
                    List<Link> links = new ArrayList<>();
                    String handler = null;
                    String audit = null;
                    String table = null;
                    for (Artifact a : context.artifacts()) {
                        if ("java.method".equals(a.kind()) && a.qualifiedName() != null
                                && a.qualifiedName().startsWith("example.web.OwnerController#find(")) {
                            handler = a.id();
                        }
                        if ("java.method".equals(a.kind()) && a.qualifiedName() != null
                                && a.qualifiedName().startsWith("example.web.OwnerController#audit(")) {
                            audit = a.id();
                        }
                        if ("db.table".equals(a.kind()) && a.id().toLowerCase(java.util.Locale.ROOT)
                                .endsWith(":" + TABLE)) {
                            table = a.id();
                        }
                    }
                    if (handler != null) {
                        links.add(new Link(TEST_ID + ":tests:" + handler, TEST_ID, handler, "tests",
                                Confidence.EXACT, "fixture tests", Map.of(), PRODUCER, "fixture",
                                List.of(evidence(TEST_SOURCE))));
                    }
                    // The forward trace harvests only a DIRECT java.method -> db.table reads/writes edge
                    // (EntrypointTraceReadModel.harvestDirectTables); nothing on this classpath emits one for a
                    // MyBatis call, so the fixture emits the producer shape a JDBC/native-query plugin would.
                    if (handler != null && table != null) {
                        links.add(new Link(handler + ":reads:" + table, handler, table, "reads", Confidence.INFERRED,
                                "fixture reads", Map.of(), PRODUCER, "fixture",
                                List.of(evidence("src/main/java/example/web/OwnerController.java"))));
                    }
                    // The audit handler reads owners directly and has AUDIT_TESTS linked test methods, so its trace has
                    // a table (no no_persistence_hop diagnostic) and a tests segment longer than one page.
                    if (audit != null && table != null) {
                        links.add(new Link(audit + ":reads:" + table, audit, table, "reads", Confidence.INFERRED,
                                "fixture reads", Map.of(), PRODUCER, "fixture",
                                List.of(evidence("src/main/java/example/web/OwnerController.java"))));
                        for (int i = 1; i <= AUDIT_TESTS; i++) {
                            links.add(new Link(auditTestId(i) + ":tests:" + audit, auditTestId(i), audit, "tests",
                                    Confidence.EXACT, "fixture tests", Map.of(), PRODUCER, "fixture",
                                    List.of(evidence(AUDIT_TEST_SOURCE))));
                        }
                    }
                    return links;
                });
            }
        };
    }

    private static Evidence evidence(String path) {
        return new Evidence(PRODUCER, path, 1, 1, "fixture", "fixture graph", Confidence.EXACT);
    }

    @Override
    public void close() {
        service.release();
    }
}
