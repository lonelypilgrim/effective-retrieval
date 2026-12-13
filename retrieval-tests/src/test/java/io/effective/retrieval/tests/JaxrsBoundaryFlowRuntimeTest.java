package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.jaxrs.JaxrsRetrievalPlugin;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 350 — US2 and FR-024, at the real service layer.
 *
 * <p>A route artifact that nothing can walk from is a search result, not a graph node. These tests
 * exercise the registry-driven {@code trace_boundary_flow} over the plugin-owned
 * {@code jaxrs.endpoint.handled_by} bridge — the path that makes the programme's
 * {@code URL → handler → service → table} promise true for JAX-RS.
 */
class JaxrsBoundaryFlowRuntimeTest {

    private static final String GENERATION = "fixture-generation";
    private static final String ENTRY_ID = "jaxrs.endpoint:com.acme.AccountResource#getAccount(String)";
    private static final String HANDLER_ID = "java.method:com.acme.AccountResource#getAccount(String)";
    private static final String TABLE_ID = "db.table:public.account";

    @TempDir
    Path projectRoot;

    @Test
    @DisplayName("US2 AS1 — the forward trace resolves the handler and reaches the db.table sink")
    void theForwardTraceResolvesTheHandlerAndReachesTheTableSink() {
        RetrievalService service = indexedService(artifacts(true), links(true));

        EntrypointTraceResult trace = service.traceFromEntrypoint("/accounts/{id}", null,
                RetrievalControls.defaults(), null);

        assertThat(trace.candidates()).extracting(EntrypointTraceResult.EntrypointCandidate::artifactId).contains(ENTRY_ID);
        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("entrypoint.no_match", "entrypoint.unresolved_handler");
        // The handler resolves over the plugin-OWNED namespaced bridge, not over `calls`.
        assertThat(trace.candidates().getFirst().handler().linkType())
                .isEqualTo("jaxrs.endpoint.handled_by");
        assertThat(trace.candidates().getFirst().handler().artifactId()).isEqualTo(HANDLER_ID);
        // The walk runs from the java.method, which is where the `calls` edges live — that is the
        // whole reason entrypointKinds() declares a single-hop chain instead of SELF.
        assertThat(trace.downstreamCalls()).extracting(TraceHop::artifactId)
                .contains("java.method:com.acme.AccountService#find(String)",
                        "java.method:com.acme.AccountDao#load(String)");
        assertThat(trace.tables()).extracting(TraceHop::artifactId).contains(TABLE_ID);
    }

    @Test
    @DisplayName("US2 AS2 / FR-024 — with no handler java.method, the outcome is TYPED, not empty")
    void withNoHandlerMethodTheOutcomeIsTypedNotEmpty() {
        // FR-024: the plugin does not require java-source. The endpoint is still a first-class node
        // carrying its template, verbs and role.entry; there is simply no bridge (FR-017a forbids a
        // dangling one), and the boundary tool must SAY so rather than return an empty result an
        // agent would read as "this route does nothing".
        RetrievalService service = indexedService(artifacts(false), links(false));

        EntrypointTraceResult trace = service.traceFromEntrypoint("/accounts/{id}", null,
                RetrievalControls.defaults(), null);

        assertThat(trace.candidates()).extracting(EntrypointTraceResult.EntrypointCandidate::artifactId).contains(ENTRY_ID);
        assertThat(trace.candidates()).singleElement()
                .satisfies(candidate -> assertThat(candidate.handler()).isNull());
        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .contains("entrypoint.unresolved_handler");
        assertThat(trace.downstreamCalls()).isEmpty();
    }

    @Test
    @DisplayName("a URL-bearing kind is traced by URL, not by artifact id — the shared contract")
    void aUrlBearingKindIsTracedByUrlNotByArtifactId() {
        RetrievalService service = indexedService(artifacts(true), links(true));

        EntrypointTraceResult trace = service.traceFromEntrypoint(ENTRY_ID, null,
                RetrievalControls.defaults(), null);

        // This is NOT a defect this feature introduces; it is the read model's existing contract,
        // shared with `spring.endpoint` and `web.mapping`: an artifact carrying `urlPatterns` is
        // matched by the URL specificity matcher and is deliberately EXCLUDED from the name/id
        // branch, which exists for the kinds that have no URL (scheduling.*). Passing an id here
        // yields an honest, typed `entrypoint.no_match` rather than a silent empty — which is the
        // property worth pinning, because it is what tells an agent to retry with the URL.
        assertThat(trace.candidates()).isEmpty();
        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .containsExactly("entrypoint.no_match");
    }

    private RetrievalService indexedService(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, GENERATION);
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        GraphSnapshot snapshot = graphStore.build(GENERATION, GENERATION, artifacts, links);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot), snapshot);
        new IndexingManifestStore().save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GENERATION, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-26T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                new IndexingManifestStore(), projectRoot)
                // Built from the REAL plugin, so the registry learns jaxrs.endpoint and its handler
                // chain exactly as it would at runtime — a hand-written registration here would test
                // the fixture rather than the plugin.
                .withEntrypointKindRegistry(EntrypointKindRegistry.build(
                        List.of(new JaxrsRetrievalPlugin())));
    }

    private static List<Artifact> artifacts(boolean withJavaMethods) {
        List<Artifact> a = new ArrayList<>();
        a.add(art(ENTRY_ID, "jaxrs.endpoint", "/accounts/{id}",
                "com.acme.AccountResource#getAccount(String)",
                "src/main/java/com/acme/AccountResource.java", 12,
                Map.of("architecturalRole", "role.entry",
                        "urlPatterns", List.of("/accounts/{id}"),
                        "httpMethods", List.of("GET"),
                        "handlerType", "com.acme.AccountResource",
                        "handlerMethod", "getAccount",
                        "rootDeclaration", "class")));
        if (withJavaMethods) {
            a.add(art(HANDLER_ID, "java.method", "getAccount",
                    "com.acme.AccountResource#getAccount(String)",
                    "src/main/java/com/acme/AccountResource.java", 12, Map.of()));
            a.add(art("java.method:com.acme.AccountService#find(String)", "java.method", "find",
                    "com.acme.AccountService#find(String)",
                    "src/main/java/com/acme/AccountService.java", 6, Map.of()));
            a.add(art("java.method:com.acme.AccountDao#load(String)", "java.method", "load",
                    "com.acme.AccountDao#load(String)",
                    "src/main/java/com/acme/AccountDao.java", 5, Map.of()));
            a.add(art(TABLE_ID, "db.table", "account", "public.account",
                    "src/main/resources/schema.sql", 1, Map.of()));
        }
        return a;
    }

    private static List<Link> links(boolean withJavaMethods) {
        List<Link> l = new ArrayList<>();
        if (!withJavaMethods) {
            return l;
        }
        l.add(link(ENTRY_ID, HANDLER_ID, "jaxrs.endpoint.handled_by", Confidence.EXACT, "jaxrs"));
        l.add(link(HANDLER_ID, "java.method:com.acme.AccountService#find(String)", "calls",
                Confidence.EXACT, "java-source"));
        l.add(link("java.method:com.acme.AccountService#find(String)",
                "java.method:com.acme.AccountDao#load(String)", "calls", Confidence.EXACT, "java-source"));
        l.add(link("java.method:com.acme.AccountDao#load(String)", TABLE_ID, "reads",
                Confidence.INFERRED, "mybatis"));
        return l;
    }

    private static Artifact art(String id, String kind, String name, String qualifiedName,
            String sourcePath, int line, Map<String, Object> fields) {
        Evidence evidence = new Evidence("trace-fixture", sourcePath, line, line, name, "fixture",
                Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qualifiedName, "summary " + name,
                "search " + name + " " + qualifiedName, sourcePath + ":L" + line, fields,
                "trace-fixture", GENERATION, List.of(evidence));
    }

    private static Link link(String sourceId, String targetId, String type, Confidence confidence,
            String producer) {
        Evidence evidence = new Evidence(producer, "src/links/" + type + ".txt", 1, 1, type,
                "fixture " + type, confidence);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, confidence,
                "fixture " + type, Map.of(), producer, GENERATION, List.of(evidence));
    }
}
