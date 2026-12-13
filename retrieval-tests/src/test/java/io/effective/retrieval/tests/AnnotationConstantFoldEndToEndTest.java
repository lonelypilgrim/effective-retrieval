package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.GetArtifactTool;
import io.effective.retrieval.mcp.tools.TraceFromEntrypointTool;
import io.effective.retrieval.mcp.tools.TraceFromTableTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 517 plan Tests #10: the shipped plugin set indexes a tree in which all four consumers read
 * cross-file constants through the CLI {@code index} verb. The folded values are what both served surfaces
 * return (CLI JSON equals the MCP payload byte for byte); {@code trace-from-table SyncopeUser} reaches the
 * entity whose {@code @Table} name is a constant; a Spring endpoint left without a URL by an unfoldable
 * prefix still traces to its handler; and every consumer's unfoldable site is counted in the index manifest.
 */
class AnnotationConstantFoldEndToEndTest {

    private static final String SRC = "src/main/java/org/acme/";

    @TempDir
    static Path projectRoot;

    private static RetrievalService service;
    private static GraphSnapshot snapshot;

    @BeforeAll
    static void indexTheTree() throws Exception {
        write("pom.xml", "<project><modelVersion>4.0.0</modelVersion><groupId>org.acme</groupId>"
                + "<artifactId>acme</artifactId><version>1</version></project>\n");
        write("retrieval-profile.yml", """
                pluginSettings:
                  annotation-entrypoint:
                    annotations: [FixtureEntry]
                    attributeMapping:
                      path: urlPatterns
                """);
        write(SRC + "Names.java", """
                package org.acme;
                public interface Names {
                    String ROOT = "/api";
                    String ACCOUNTS = "/accounts";
                    String PROCESS = "/process";
                }
                """);
        write(SRC + "FixtureEntry.java", """
                package org.acme;
                public @interface FixtureEntry { String path() default ""; }
                """);
        write(SRC + "JPAUser.java", """
                package org.acme;
                import jakarta.persistence.Column;
                import jakarta.persistence.Entity;
                import jakarta.persistence.Id;
                import jakarta.persistence.Table;
                @Entity
                @Table(name = JPAUser.TABLE)
                public class JPAUser {
                    public static final String TABLE = "SyncopeUser";
                    @Id Long id;
                    @Column(name = Missing.COLUMN) String name;
                }
                """);
        write(SRC + "JPARole.java", """
                package org.acme;
                import jakarta.persistence.Entity;
                import jakarta.persistence.Id;
                import jakarta.persistence.Table;
                @Entity
                @Table(name = JPAUser.TABLE + "Role")
                public class JPARole { @Id Long id; }
                """);
        write(SRC + "AccountResource.java", """
                package org.acme;
                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                @Path(Names.ROOT + Names.ACCOUNTS)
                public class AccountResource {
                    @GET public String list() { return ""; }
                }
                """);
        write(SRC + "OrderController.java", """
                package org.acme;
                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.RestController;
                @RestController
                @RequestMapping(Names.ROOT)
                public class OrderController {
                    @GetMapping("/orders") public String list() { return ""; }
                }
                """);
        write(SRC + "NoUrlController.java", """
                package org.acme;
                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RequestMapping;
                import org.springframework.web.bind.annotation.RestController;
                @RestController
                @RequestMapping(Missing.ROOT)
                public class NoUrlController {
                    @GetMapping("/x") public String handle() { return helper(); }
                    String helper() { return ""; }
                }
                """);
        write(SRC + "MissingResource.java", """
                package org.acme;
                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                @Path(Missing.PATH)
                public class MissingResource {
                    @GET public String list() { return ""; }
                }
                """);
        write(SRC + "StopJob.java", """
                package org.acme;
                public class StopJob {
                    @FixtureEntry(path = Missing.ENTRY) public void stop() { }
                }
                """);
        write(SRC + "ProcessJob.java", """
                package org.acme;
                public class ProcessJob {
                    @FixtureEntry(path = Names.PROCESS) public void run() { }
                }
                """);
        service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(new String[]{"index", projectRoot.toString(), "--format", "json"},
                new RetrievalCliFacade(service), new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(code).as(err.toString(StandardCharsets.UTF_8)).isZero();
        snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    private static void write(String relative, String body) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, body, StandardCharsets.UTF_8);
    }

    private static String cli(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(args, new RetrievalCliFacade(service),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertThat(code).isZero();
        return out.toString(StandardCharsets.UTF_8).trim();
    }

    private static McpRetrievalFacade mcp() {
        return new McpRetrievalFacade(service);
    }

    private static Artifact only(String kind, String handlerType) {
        List<Artifact> matches = StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .filter(a -> kind.equals(a.kind()))
                .filter(a -> handlerType == null || handlerType.equals(a.fields().get("handlerType"))
                        || a.id().contains(handlerType))
                .toList();
        assertThat(matches).as(kind + " " + handlerType).hasSize(1);
        return matches.get(0);
    }

    /** The artifact as both surfaces serve it, asserted byte-equal. */
    private static String served(String artifactId) {
        String cli = cli("get", artifactId, "--format", "json");
        String mcp = ResponseJson.toJson(GetArtifactTool.toPayload(
                new GetArtifactTool(mcp()).handle(Map.of("artifactId", artifactId))));
        assertThat(cli).as("CLI JSON equals the MCP payload for " + artifactId).isEqualTo(mcp);
        return cli;
    }

    @Test
    void everyConsumerServesTheFoldedValueOnBothSurfaces() {
        Artifact jaxrs = only("jaxrs.endpoint", "org.acme.AccountResource");
        assertThat(jaxrs.fields().get("urlPatterns")).isEqualTo(List.of("/api/accounts"));
        assertThat(served(jaxrs.id())).contains("/api/accounts");

        Artifact spring = only("spring.endpoint", "org.acme.OrderController");
        assertThat(spring.fields().get("urlPatterns")).isEqualTo(List.of("/api/orders"));
        assertThat(served(spring.id())).contains("/api/orders");

        Artifact entrypoint = only("entrypoint.annotated", "org.acme.ProcessJob");
        assertThat(entrypoint.fields().get("urlPatterns")).isEqualTo(List.of("/process"));
        assertThat(served(entrypoint.id())).contains("/process");

        Artifact user = snapshot.artifact("jpa.entity:org.acme.JPAUser").orElseThrow();
        assertThat(user.fields()).containsEntry("table", "SyncopeUser").containsEntry("tableConfidence", "EXACT");
        assertThat(snapshot.artifact((String) user.fields().get("tableId"))).as("the db.table the name mints")
                .isPresent();
        assertThat(served(user.id())).contains("SyncopeUser");
        assertThat(snapshot.artifact("jpa.entity:org.acme.JPARole").orElseThrow().fields())
                .containsEntry("table", "SyncopeUserRole");
    }

    /**
     * A consumer's served values change for unchanged source, so each folding plugin's version moved: a fact
     * cache written by a pre-517 plugin is then not reused (merge base: jaxrs 0.1.0, jpa-hibernate 0.1.1,
     * spring-beans 0.1.1, annotation-entrypoint 0.1.0).
     */
    @Test
    void everyFoldingConsumerBumpedItsVersion() {
        Map<String, String> versions = new java.util.TreeMap<>();
        java.util.ServiceLoader.load(io.effective.retrieval.core.api.plugin.RetrievalPlugin.class)
                .forEach(plugin -> versions.put(plugin.descriptor().id(), plugin.descriptor().version()));
        assertThat(versions).containsEntry("jaxrs", "0.1.1").containsEntry("jpa-hibernate", "0.1.2")
                .containsEntry("spring-beans", "0.1.2").containsEntry("annotation-entrypoint", "0.1.1");
    }

    /**
     * FR-005: each consumer's unfoldable site reaches the persisted index manifest, the file the per-corpus
     * counts are read from, under its plugin's status with the operand and reason named.
     */
    @Test
    void everyConsumersUnfoldableSiteReachesTheIndexManifest() {
        IndexingManifest manifest = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(projectRoot)).orElseThrow();
        Map<String, String> codes = Map.of("jaxrs", "jaxrs.path.unresolved",
                "jpa-hibernate", "jpa.attribute_unresolved", "spring-beans", "spring.mapping_path_unresolved",
                "annotation-entrypoint", "annotation-entrypoint.attribute_unresolved");
        Map<String, List<String>> reported = new java.util.TreeMap<>();
        for (PluginStatus status : manifest.pluginStatuses()) {
            String code = codes.get(status.pluginId());
            if (code != null) {
                reported.put(status.pluginId(), status.diagnostics().stream().filter(d -> d.code().equals(code))
                        .map(d -> d.sourceLocation() + " " + d.details().get("operand") + " "
                                + d.details().get("reason"))
                        .toList());
            }
        }
        assertThat(reported).containsExactlyInAnyOrderEntriesOf(Map.of(
                "jaxrs", List.of(SRC + "MissingResource.java Missing.PATH unbound"),
                "jpa-hibernate", List.of(SRC + "JPAUser.java Missing.COLUMN unbound"),
                "spring-beans", List.of(SRC + "NoUrlController.java Missing.ROOT unbound"),
                "annotation-entrypoint", List.of(SRC + "StopJob.java Missing.ENTRY unbound")));
    }

    @Test
    void traceFromTableReachesTheEntityWhoseTableNameIsAConstant() {
        String cli = cli("trace-from-table", "SyncopeUser", "--format", "json");
        String mcp = ResponseJson.toJson(TraceFromTableTool.toPayload(
                new TraceFromTableTool(mcp()).handle(Map.of("tableName", "SyncopeUser"))));
        assertThat(cli).isEqualTo(mcp);
        assertThat(cli).contains("jpa.entity:org.acme.JPAUser").doesNotContain("jpa.entity:org.acme.JPARole");
    }

    @Test
    void aSpringEndpointLeftWithoutAUrlStillTracesToItsHandler() {
        Artifact noUrl = only("spring.endpoint", "org.acme.NoUrlController");
        assertThat(noUrl.fields()).containsEntry("urlPatterns", List.of()).containsEntry("classLevelPath", "");
        String cli = cli("trace-boundary-flow", "--entrypoint", noUrl.id(), "--format", "json");
        String mcp = ResponseJson.toJson(TraceFromEntrypointTool.toPayload(
                new TraceFromEntrypointTool(mcp()).handle(Map.of("entrypoint", noUrl.id()))));
        assertThat(cli).isEqualTo(mcp);
        assertThat(cli).contains("org.acme.NoUrlController#handle()").contains("org.acme.NoUrlController#helper()");
    }
}
