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
import io.effective.retrieval.plugin.annotationentrypoint.AnnotationEntrypointRetrievalPlugin;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 249 (T036 / US3, C14, §5.4/§5.5, SC-005; post-impl H1) — end-to-end: a profile-declared
 * annotation entrypoint → service → DAO → MyBatis statement → {@code db.table}.
 * {@code trace_boundary_flow {entrypoint:<id>}} resolves the handler over the single-hop
 * {@code entrypoint.annotated.handled_by} bridge to the underlying {@code java.method}, then returns a
 * non-empty forward path and a {@code db.table} sink — here surfaced in the trace's {@code tables} segment
 * via the direct {@code java.method → reads → db.table} harvest, which is how Feature A's MyBatis-minted
 * statement+table chain (also present) composes with Feature B's forward trace.
 *
 * <p>The graph is a self-contained persisted fixture (no real Alfresco source, aggregate-only): the
 * forward {@code calls}* walk is method-anchored, so the table is harvested off the reached DAO
 * {@code java.method} that {@code reads} the table — the same {@code harvestDirectTables} path the four
 * existing kinds use. The service is built through the runtime factory so the registry recognizes the new
 * {@code entrypoint.annotated} kind and its handled_by handler chain.
 */
class AnnotationEntrypointBoundaryFlowRuntimeTest {

    private static final String GENERATION = "fixture-generation";
    private static final String ENTRY_ID = "entrypoint.annotated:com.acme.AccountResource#list()";
    private static final String TABLE_ID = "db.table:public.account";

    @TempDir
    Path projectRoot;

    @Test
    void annotatedEntrypointForwardTraceReachesDbTableSink() {
        RetrievalService service = indexedService(artifacts(), links());

        EntrypointTraceResult trace = service.traceFromEntrypoint(ENTRY_ID, null,
                RetrievalControls.defaults(), null);

        // Non-empty forward path from the SELF-resolved entrypoint, no honest-empty diagnostics.
        assertThat(trace.candidates()).extracting(c -> c.artifactId()).contains(ENTRY_ID);
        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("entrypoint.no_match", "entrypoint.unresolved_handler");
        assertThat(trace.downstreamCalls()).extracting(TraceHop::artifactId)
                .contains("java.method:com.acme.AccountService#findAll()",
                        "java.method:com.acme.AccountDao#find()");

        // C14/SC-005: the db.table sink is reachable from the entrypoint (tables segment non-empty).
        assertThat(trace.tables()).extracting(TraceHop::artifactId).contains(TABLE_ID);
    }

    private RetrievalService indexedService(List<Artifact> artifacts, List<Link> links) {
        // Populate Lucene + graph + manifest (the direct-table harvest resolves reached methods via the
        // Lucene-backed getArtifact lookup), then inject the registry built from the new plugin so the
        // SELF entrypoint.annotated kind is recognized — mirrors the core-runtime TraceServiceTestSupport.
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, GENERATION);
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        GraphSnapshot snapshot = graphStore.build(GENERATION, GENERATION, artifacts, links);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot), snapshot);
        new IndexingManifestStore().save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GENERATION, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-06-17T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                new IndexingManifestStore(), projectRoot)
                .withEntrypointKindRegistry(EntrypointKindRegistry.build(
                        List.of(new AnnotationEntrypointRetrievalPlugin())));
    }

    private static List<Artifact> artifacts() {
        List<Artifact> a = new ArrayList<>();
        a.add(art(ENTRY_ID, "entrypoint.annotated", "/accounts",
                "com.acme.AccountResource#list()", "src/main/java/com/acme/AccountResource.java", 8,
                Map.of("architecturalRole", "role.entry")));
        a.add(art("java.method:com.acme.AccountResource#list()", "java.method", "list",
                "com.acme.AccountResource#list", "src/main/java/com/acme/AccountResource.java", 8, Map.of()));
        a.add(art("java.method:com.acme.AccountService#findAll()", "java.method", "findAll",
                "com.acme.AccountService#findAll", "src/main/java/com/acme/AccountService.java", 6, Map.of()));
        a.add(art("java.method:com.acme.AccountDao#find()", "java.method", "find",
                "com.acme.AccountDao#find", "src/main/java/com/acme/AccountDao.java", 5, Map.of()));
        a.add(art("mybatis.statement:com.acme.AccountMapper.find", "mybatis.statement", "find",
                "com.acme.AccountMapper.find", "src/main/resources/AccountMapper.xml", 3, Map.of()));
        a.add(art(TABLE_ID, "db.table", "account", "public.account",
                "src/main/resources/schema.sql", 1, Map.of()));
        return a;
    }

    private static List<Link> links() {
        List<Link> l = new ArrayList<>();
        // Post-impl H1: the bridge entrypoint → its java.method uses the plugin-owned namespaced link
        // entrypoint.annotated.handled_by (minted by the annotation-entrypoint plugin's link extractor in
        // real runs; supplied here for the self-contained graph). The handler resolves over this hop and the
        // forward calls* walk runs from the underlying method.
        l.add(link(ENTRY_ID, "java.method:com.acme.AccountResource#list()",
                "entrypoint.annotated.handled_by", Confidence.INFERRED, "annotation-entrypoint"));
        l.add(link("java.method:com.acme.AccountResource#list()",
                "java.method:com.acme.AccountService#findAll()", "calls", Confidence.EXACT, "java-source"));
        l.add(link("java.method:com.acme.AccountService#findAll()",
                "java.method:com.acme.AccountDao#find()", "calls", Confidence.EXACT, "java-source"));
        // Feature A: the MyBatis statement reads the table (the realistic sink chain).
        l.add(link("mybatis.statement:com.acme.AccountMapper.find", TABLE_ID, "reads",
                Confidence.INFERRED, "mybatis"));
        // The reached DAO method directly reads the table → harvested into the trace's tables segment.
        l.add(link("java.method:com.acme.AccountDao#find()", TABLE_ID, "reads",
                Confidence.INFERRED, "mybatis"));
        return l;
    }

    private static Artifact art(String id, String kind, String name, String qualifiedName,
                                String sourcePath, int line, Map<String, Object> fields) {
        Evidence evidence = new Evidence("trace-fixture", sourcePath, line, line, name, "fixture",
                Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qualifiedName, "summary " + name,
                "search " + name + " " + qualifiedName, sourcePath + ":L" + line, fields, "trace-fixture",
                GENERATION, List.of(evidence));
    }

    private static Link link(String sourceId, String targetId, String type, Confidence confidence,
                             String producer) {
        Evidence evidence = new Evidence(producer, "src/links/" + type + ".txt", 1, 1, type,
                "fixture " + type, confidence);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, confidence,
                "fixture " + type, Map.of(), producer, GENERATION, List.of(evidence));
    }
}
