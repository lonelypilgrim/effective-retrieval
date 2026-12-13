package contract;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.TraceFromEntrypointTool;
import io.effective.retrieval.mcp.tools.TraceFromTableTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 (T039, SC-005/FR-015) — MCP and CLI produce equivalent results for identical inputs on BOTH
 * trace tools, driven through ONE real INDEXED {@link RetrievalService} (not a canned stub): each facade
 * wraps the same indexed service, so the read-models, ordering, and projected tool payloads must be
 * byte-identical across the two surfaces.
 */
class TraceSurfaceParityTest {

    @TempDir
    Path projectRoot;

    @Test
    void entrypointTraceIsEquivalentAcrossMcpAndCliOnARealIndexedService() {
        RetrievalService service = springMyBatisService();
        EntrypointTraceResult mcp = new McpRetrievalFacade(service)
                .traceFromEntrypoint("/users/{id}", "GET", RetrievalControls.defaults(), null);
        EntrypointTraceResult cli = new RetrievalCliFacade(service)
                .traceFromEntrypoint("/users/{id}", "GET", RetrievalControls.defaults(), null);

        // The trace actually resolved a candidate (proves we drove a real index, not an empty stub).
        assertThat(mcp.candidates()).extracting(EntrypointCandidate::artifactId)
                .containsExactly("spring.endpoint:UsersController.get");
        assertThat(cli).isEqualTo(mcp);
        assertThat(TraceFromEntrypointTool.toPayload(cli).toString())
                .isEqualTo(TraceFromEntrypointTool.toPayload(mcp).toString());
    }

    @Test
    void tableTraceIsEquivalentAcrossMcpAndCliOnARealIndexedService() {
        RetrievalService service = myBatisJpaService();
        TableTraceResult mcp = new McpRetrievalFacade(service)
                .traceFromTable("orders", RetrievalControls.defaults(), null);
        TableTraceResult cli = new RetrievalCliFacade(service)
                .traceFromTable("orders", RetrievalControls.defaults(), null);

        assertThat(mcp.statementReadersWriters()).isNotEmpty();
        assertThat(mcp.entityRepositoryMappers()).isNotEmpty();
        assertThat(cli).isEqualTo(mcp);
        assertThat(TraceFromTableTool.toPayload(cli).toString())
                .isEqualTo(TraceFromTableTool.toPayload(mcp).toString());
    }

    // ----------------------------------------------------------------- fixtures (inline, real-indexed)

    private RetrievalService springMyBatisService() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("spring.endpoint:UsersController.get", "spring.endpoint", "GET /users/{id}",
                "com.x.UsersController#get", "src/main/java/com/x/UsersController.java:L20",
                Map.of("urlPatterns", List.of("/users/{id}"), "httpMethods", List.of("GET"))));
        a.add(art("java.method:UsersController.get", "java.method", "get", "com.x.UsersController#get",
                "src/main/java/com/x/UsersController.java:L21", Map.of()));
        a.add(art("java.method:UserService.find", "java.method", "find", "com.x.UserService#find",
                "src/main/java/com/x/UserService.java:L12", Map.of()));
        l.add(link("spring.endpoint:UsersController.get", "java.method:UsersController.get",
                "spring.endpoint.handled_by"));
        l.add(link("java.method:UsersController.get", "java.method:UserService.find", "calls"));
        return build(a, l);
    }

    private RetrievalService myBatisJpaService() {
        List<Artifact> a = new ArrayList<>();
        List<Link> l = new ArrayList<>();
        a.add(art("db.table:public.orders", "db.table", "orders", "public.orders",
                "src/main/resources/schema.sql:L1", Map.of()));
        a.add(art("mybatis.statement:OrderMapper.selectById", "mybatis.statement", "selectById",
                "com.x.OrderMapper.selectById", "src/main/resources/OrderMapper.xml:L3", Map.of()));
        a.add(art("java.interface:OrderMapper", "java.interface", "OrderMapper", "com.x.OrderMapper",
                "src/main/java/com/x/OrderMapper.java:L5", Map.of()));
        a.add(art("jpa.entity:Order", "jpa.entity", "Order", "com.x.Order",
                "src/main/java/com/x/Order.java:L10", Map.of()));
        a.add(art("springdata.repository:OrderRepository", "springdata.repository", "OrderRepository",
                "com.x.OrderRepository", "src/main/java/com/x/OrderRepository.java:L4", Map.of()));
        l.add(link("db.table:public.orders", "mybatis.statement:OrderMapper.selectById", "table.read_by"));
        l.add(link("java.interface:OrderMapper", "mybatis.statement:OrderMapper.selectById",
                "class.implements_statement"));
        l.add(link("jpa.entity:Order", "db.table:public.orders", "maps_to"));
        l.add(link("springdata.repository:OrderRepository", "jpa.entity:Order", "repository_for_entity"));
        return build(a, l);
    }

    private RetrievalService build(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("generation-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-06-09T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot)
                // Feature 249: the registry-driven read model recognizes spring.endpoint/web.mapping/
                // scheduling only when an owner plugin declares them; supply those declarations here so the
                // parity trace resolves (the same declarations the owner plugins contribute in production).
                .withEntrypointKindRegistry(EntrypointKindRegistry.build(List.of(entrypointKindPlugin())));
    }

    private static RetrievalPlugin entrypointKindPlugin() {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("parity-entrypoints", "0.1.0", List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<EntrypointKindDeclaration> entrypointKinds() {
                return List.of(
                        new EntrypointKindDeclaration("spring.endpoint",
                                List.of("spring.endpoint.handled_by")),
                        new EntrypointKindDeclaration("web.mapping",
                                List.of("web.routes_to", "web.handled_by")),
                        new EntrypointKindDeclaration("scheduling.scheduled_method",
                                List.of("scheduling.runs")),
                        new EntrypointKindDeclaration("scheduling.quartz_job", List.of("scheduling.runs")));
            }
        };
    }

    private Artifact art(String id, String kind, String name, String qualifiedName, String sourceLocation,
                         Map<String, Object> fields) {
        Evidence ev = new Evidence("parity", sourceLocation.substring(0, sourceLocation.indexOf(":L")),
                1, 1, name, "f", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                "search " + name + " " + qualifiedName, sourceLocation, fields, "parity",
                "generation-1", List.of(ev));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence ev = new Evidence("parity", "src/link.xml", 1, 1, type, "f", Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "f", Map.of(), "parity", "generation-1", List.of(ev));
    }
}
