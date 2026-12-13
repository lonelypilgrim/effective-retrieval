package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.plugin.scheduling.SchedulingRetrievalPlugin;
import io.effective.retrieval.plugin.spring.SpringBeansRetrievalPlugin;
import io.effective.retrieval.plugin.webxml.WebXmlRetrievalPlugin;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 249 (T004, the #1 risk gate / SC-001) — byte-identical GOLDEN characterization of the FULL
 * {@code trace_boundary_flow} (forward) envelope for the four EXISTING entrypoint kinds, driven END-TO-END
 * through {@link RetrievalService#traceFromEntrypoint} via a service built by
 * {@link RetrievalRuntimeFactory#withPlugins} + {@code create()} (so the registry build / setter / ctor
 * threading the B1 refactor introduces is exercised, M-1).
 *
 * <p>Captured GREEN against the UNREFACTORED code (the hardcoded {@code ENTRYPOINT_KINDS} set + the
 * {@code resolveHandler} switch). After the registry refactor, this SAME test (no edits) MUST stay green
 * with 0 diffs: same candidates, same resolved handler hop (including the web TWO-HOP
 * {@code web.routes_to}→{@code web.handled_by} chain and the scheduling {@code scheduling.runs} hop with
 * its per-hop MIN(targetId) tie-break), same downstream / tables / tests segments, and the same
 * diagnostics. The fixture graph is persisted to disk; the trace path reads the on-disk snapshot, so the
 * test is independent of Lucene freshness.
 */
class EntrypointKindGoldenRuntimeTest {

    private static final String GENERATION = "fixture-generation";

    @TempDir
    Path projectRoot;

    private RetrievalService indexedService(List<Artifact> artifacts, List<Link> links) {
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        GraphSnapshot snapshot = graphStore.build(GENERATION, GENERATION, artifacts, links);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot), snapshot);
        var search = new io.effective.retrieval.index.lucene.LuceneArtifactSearch();
        try {
            search.indexFullRebuildToWorkspace(IndexingCoordinator.workspacePath(projectRoot), artifacts, GENERATION);
        } finally {
            search.close();
        }
        new IndexingManifestStore().save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GENERATION, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-06-17T08:00:00Z"));
        // Build the service through the runtime factory with the four kinds' OWNER plugins so the B1
        // registry is built from their entrypointKinds() declarations and injected (post-refactor); the
        // factory create() also works pre-refactor (the read model uses the hardcoded set). The trace
        // path reads the on-disk snapshot regardless of (STALE) Lucene freshness.
        return RetrievalRuntimeFactory.withPlugins(List.of(new SpringBeansRetrievalPlugin(),
                new WebXmlRetrievalPlugin(), new SchedulingRetrievalPlugin())).create(projectRoot);
    }

    @Test
    void springEndpointForwardTraceEnvelopeIsByteIdentical() {
        RetrievalService service = indexedService(springFixtureArtifacts(), springFixtureLinks());

        EntrypointTraceResult result = service.traceFromEntrypoint("/users/{id}", null,
                RetrievalControls.defaults(), null);

        // Candidates: exactly one, the spring.endpoint, rank/reason pinned.
        assertThat(result.candidates()).singleElement().satisfies(c -> {
            assertThat(c.artifactId()).isEqualTo("spring.endpoint:UsersController.get");
            assertThat(c.kind()).isEqualTo("spring.endpoint");
            // Captured-actual specificity rank for a single-segment templated pattern (characterization).
            assertThat(c.specificityRank()).isEqualTo(1);
            assertThat(c.specificityReason()).isNotBlank();
            assertThat(c.unresolvedReason()).isNull();
        });
        // Resolved handler: single-hop spring.endpoint.handled_by → the java.method, EXACT.
        EntrypointCandidate candidate = result.candidates().get(0);
        assertThat(candidate.handler()).isNotNull();
        assertThat(candidate.handler().artifactId()).isEqualTo("java.method:UsersController.get");
        assertThat(candidate.handler().linkType()).isEqualTo("spring.endpoint.handled_by");
        assertThat(candidate.handler().confidence()).isEqualTo(Confidence.EXACT);
        // Downstream calls (ordered by distance,id): service then mapper method.
        assertThat(result.downstreamCalls()).extracting(TraceHop::artifactId)
                .containsExactly("java.method:UserService.find", "java.method:UserMapper.selectById");
        // No direct method→table edge in this fixture → honest-empty tables + the no_persistence_hop info.
        assertThat(result.tables()).isEmpty();
        // Covering test for the handler method.
        assertThat(result.tests()).extracting(TraceHop::artifactId)
                .containsExactly("test.junit.method:UsersControllerTest.getReturnsUser");
        assertThat(diagnosticCodes(result))
                .contains("entrypoint.no_persistence_hop")
                .doesNotContain("entrypoint.no_match", "entrypoint.unresolved_handler");
    }

    @Test
    void webMappingTwoHopForwardTraceEnvelopeIsByteIdentical() {
        RetrievalService service = indexedService(webFixtureArtifacts(), webFixtureLinks());

        EntrypointTraceResult result = service.traceFromEntrypoint("/legacy/report", null,
                RetrievalControls.defaults(), null);

        assertThat(result.candidates()).singleElement().satisfies(c -> {
            assertThat(c.artifactId()).isEqualTo("web.mapping:legacy");
            assertThat(c.kind()).isEqualTo("web.mapping");
        });
        // The TWO-HOP chain web.routes_to → web.handled_by lands on the java.class via web.handled_by.
        EntrypointCandidate candidate = result.candidates().get(0);
        assertThat(candidate.handler()).isNotNull();
        assertThat(candidate.handler().artifactId()).isEqualTo("java.class:LegacyServlet");
        assertThat(candidate.handler().linkType()).isEqualTo("web.handled_by");
        assertThat(candidate.handler().confidence()).isEqualTo(Confidence.EXACT);
        assertThat(result.downstreamCalls()).extracting(TraceHop::artifactId)
                .containsExactly("java.method:LegacyServlet.service");
        assertThat(diagnosticCodes(result))
                .doesNotContain("entrypoint.no_match", "entrypoint.unresolved_handler");
    }

    @Test
    void schedulingScheduledMethodForwardTraceEnvelopeIsByteIdentical() {
        RetrievalService service = indexedService(schedulingFixtureArtifacts(), schedulingFixtureLinks());

        EntrypointTraceResult result = service.traceFromEntrypoint("CleanupJob.run", null,
                RetrievalControls.defaults(), null);

        EntrypointCandidate candidate = candidateById(result,
                "scheduling.scheduled_method:CleanupJob.run");
        assertThat(candidate.kind()).isEqualTo("scheduling.scheduled_method");
        assertThat(candidate.handler()).isNotNull();
        assertThat(candidate.handler().artifactId()).isEqualTo("java.method:CleanupJob.run");
        assertThat(candidate.handler().linkType()).isEqualTo("scheduling.runs");
        assertThat(candidate.handler().confidence()).isEqualTo(Confidence.EXACT);
        assertThat(result.downstreamCalls()).extracting(TraceHop::artifactId)
                .contains("java.method:CleanupJob.purge");
    }

    @Test
    void schedulingQuartzJobForwardTraceEnvelopeIsByteIdentical() {
        RetrievalService service = indexedService(schedulingFixtureArtifacts(), schedulingFixtureLinks());

        EntrypointTraceResult result = service.traceFromEntrypoint("ReportJob", null,
                RetrievalControls.defaults(), null);

        EntrypointCandidate candidate = candidateById(result, "scheduling.quartz_job:ReportJob");
        assertThat(candidate.kind()).isEqualTo("scheduling.quartz_job");
        assertThat(candidate.handler()).isNotNull();
        assertThat(candidate.handler().artifactId()).isEqualTo("java.method:ReportJob.execute");
        assertThat(candidate.handler().linkType()).isEqualTo("scheduling.runs");
        assertThat(candidate.handler().confidence()).isEqualTo(Confidence.EXACT);
    }

    // ----------------------------------------------------------------- helpers

    private static List<String> diagnosticCodes(EntrypointTraceResult result) {
        List<String> codes = new ArrayList<>();
        result.envelope().diagnostics().forEach(d -> codes.add(d.code()));
        return codes;
    }

    private static EntrypointCandidate candidateById(EntrypointTraceResult result, String id) {
        return result.candidates().stream().filter(c -> c.artifactId().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("no candidate " + id + " in " + result.candidates()
                        .stream().map(EntrypointCandidate::artifactId).toList()));
    }

    // Spring fixture: /users/{id} → handler → service → mapper method; covering test; (no direct table).
    private static List<Artifact> springFixtureArtifacts() {
        List<Artifact> a = new ArrayList<>();
        a.add(art("spring.endpoint:UsersController.get", "spring.endpoint", "GET /users/{id}",
                "com.x.UsersController#get", "src/main/java/com/x/UsersController.java", 20,
                Map.of("urlPatterns", List.of("/users/{id}"), "httpMethods", List.of("GET"))));
        a.add(art("java.method:UsersController.get", "java.method", "get", "com.x.UsersController#get",
                "src/main/java/com/x/UsersController.java", 21, Map.of()));
        a.add(art("java.method:UserService.find", "java.method", "find", "com.x.UserService#find",
                "src/main/java/com/x/UserService.java", 12, Map.of()));
        a.add(art("java.method:UserMapper.selectById", "java.method", "selectById",
                "com.x.UserMapper#selectById", "src/main/java/com/x/UserMapper.java", 7, Map.of()));
        a.add(art("test.junit.method:UsersControllerTest.getReturnsUser", "test.junit.method",
                "getReturnsUser", "com.x.UsersControllerTest#getReturnsUser",
                "src/test/java/com/x/UsersControllerTest.java", 30, Map.of()));
        return a;
    }

    private static List<Link> springFixtureLinks() {
        List<Link> l = new ArrayList<>();
        l.add(link("spring.endpoint:UsersController.get", "java.method:UsersController.get",
                "spring.endpoint.handled_by", Confidence.EXACT, "spring-mvc"));
        l.add(link("java.method:UsersController.get", "java.method:UserService.find", "calls",
                Confidence.EXACT, "java-calls"));
        l.add(link("java.method:UserService.find", "java.method:UserMapper.selectById", "calls",
                Confidence.EXACT, "java-calls"));
        l.add(link("test.junit.method:UsersControllerTest.getReturnsUser",
                "java.method:UsersController.get", "tests", Confidence.EXACT, "junit"));
        return l;
    }

    // web.xml: /legacy/* → servlet → handler class → method (the two-hop chain).
    private static List<Artifact> webFixtureArtifacts() {
        List<Artifact> a = new ArrayList<>();
        a.add(art("web.mapping:legacy", "web.mapping", "/legacy/*", "/legacy/*",
                "src/main/webapp/WEB-INF/web.xml", 30, Map.of("urlPatterns", List.of("/legacy/*"))));
        a.add(art("web.servlet:LegacyServlet", "web.servlet", "LegacyServlet", "com.x.LegacyServlet",
                "src/main/webapp/WEB-INF/web.xml", 20, Map.of()));
        a.add(art("java.class:LegacyServlet", "java.class", "LegacyServlet", "com.x.LegacyServlet",
                "src/main/java/com/x/LegacyServlet.java", 6, Map.of()));
        a.add(art("java.method:LegacyServlet.service", "java.method", "service",
                "com.x.LegacyServlet#service", "src/main/java/com/x/LegacyServlet.java", 9, Map.of()));
        return a;
    }

    private static List<Link> webFixtureLinks() {
        List<Link> l = new ArrayList<>();
        l.add(link("web.mapping:legacy", "web.servlet:LegacyServlet", "web.routes_to",
                Confidence.EXACT, "web-xml"));
        l.add(link("web.servlet:LegacyServlet", "java.class:LegacyServlet", "web.handled_by",
                Confidence.EXACT, "web-xml"));
        l.add(link("java.class:LegacyServlet", "java.method:LegacyServlet.service", "calls",
                Confidence.EXACT, "java-calls"));
        return l;
    }

    // scheduling: a @Scheduled method + a Quartz job, each → handler java.method via scheduling.runs.
    private static List<Artifact> schedulingFixtureArtifacts() {
        List<Artifact> a = new ArrayList<>();
        a.add(art("scheduling.scheduled_method:CleanupJob.run", "scheduling.scheduled_method",
                "CleanupJob.run", "com.x.CleanupJob#run", "src/main/java/com/x/CleanupJob.java", 14,
                Map.of()));
        a.add(art("java.method:CleanupJob.run", "java.method", "run", "com.x.CleanupJob#run",
                "src/main/java/com/x/CleanupJob.java", 14, Map.of()));
        a.add(art("java.method:CleanupJob.purge", "java.method", "purge", "com.x.CleanupJob#purge",
                "src/main/java/com/x/CleanupJob.java", 20, Map.of()));
        a.add(art("scheduling.quartz_job:ReportJob", "scheduling.quartz_job", "ReportJob",
                "com.x.ReportJob", "src/main/java/com/x/ReportJob.java", 8, Map.of()));
        a.add(art("java.method:ReportJob.execute", "java.method", "execute", "com.x.ReportJob#execute",
                "src/main/java/com/x/ReportJob.java", 9, Map.of()));
        return a;
    }

    private static List<Link> schedulingFixtureLinks() {
        List<Link> l = new ArrayList<>();
        l.add(link("scheduling.scheduled_method:CleanupJob.run", "java.method:CleanupJob.run",
                "scheduling.runs", Confidence.EXACT, "scheduling"));
        l.add(link("java.method:CleanupJob.run", "java.method:CleanupJob.purge", "calls",
                Confidence.EXACT, "java-calls"));
        l.add(link("scheduling.quartz_job:ReportJob", "java.method:ReportJob.execute",
                "scheduling.runs", Confidence.EXACT, "scheduling"));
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
