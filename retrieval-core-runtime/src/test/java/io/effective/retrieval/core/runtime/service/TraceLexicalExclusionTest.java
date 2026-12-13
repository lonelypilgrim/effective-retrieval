package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 287 (AC-010/FR-021) — {@code trace}/{@code trace_boundary_flow} never crosses a
 * {@code lexical.*} edge for EITHER {@code includeLexical} value, because {@code traceFromEntrypoint}
 * always scopes its internal flow walk to {@code allowedLinkTypes={calls}} (a non-empty scope, so the
 * unrestricted-branch flag is never consulted there).
 *
 * <p>Additionally pins a real fix this feature made while auditing walk surfaces (T002): the BARE
 * {@code explain}/{@code explain_flow} tool (no {@code to}, e.g. CLI {@code explain <id>} with no
 * {@code --link-types}) previously ran an UNRESTRICTED forward walk via
 * {@code FlowExplanationEngine} — a real, previously-unguarded default-crossing surface. It now shares
 * the SAME {@code includeLexical} quarantine as impact/traverse (default false ⇒ byte-identical).
 *
 * <p>Feature 287 REVISE fold (AC-010): the two tests above only ever exercised {@code explainFlow}
 * directly — the class's OWN javadoc claim about {@code traceFromEntrypoint}/{@code trace_boundary_flow}
 * was asserted BY ANALOGY, never directly. {@link #traceFromEntrypointNeverCrossesLexicalForEitherFlagValue()}
 * closes that gap: it drives the real {@code traceFromEntrypoint} entry point over a
 * spring.endpoint → handler → callee chain with a lexical edge hanging off the handler, for BOTH
 * {@code includeLexical} values, and asserts the {@code downstreamCalls} segment never contains the
 * lexical-adjacent artifact either way.
 */
class TraceLexicalExclusionTest {

    @TempDir
    Path projectRoot;

    private static Artifact artifact(String id, String kind) {
        return new Artifact(id, kind, "m", id, id, "s", "s", "src/x.java", Map.of(), "p", "generation-1",
                List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "test", "generation-1", List.of(evidence));
    }

    private RetrievalService index(Path root, List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(root),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(root),
                new IndexingManifest("generation-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-07-03T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                root);
    }

    @Test
    void bareExplainFlowIsByteIdenticalRegardlessOfIncludeLexicalWhenScopedToCalls() {
        // The {calls}-scoped call (mirrors traceFromEntrypoint's internal flowRunner): a lexical edge is
        // never eligible for EITHER flag value, because "lexical.resolves_config_key" != "calls".
        List<Artifact> artifacts = List.of(
                artifact("java.class:Entry", "java.class"),
                artifact("java.class:Next", "java.class"),
                artifact("config.property:db.vfs.driver", "config.property"));
        List<Link> links = List.of(
                link("java.class:Entry", "java.class:Next", "calls", Confidence.EXACT),
                link("java.class:Entry", "config.property:db.vfs.driver",
                        "lexical.resolves_config_key", Confidence.HEURISTIC));
        RetrievalService service = index(projectRoot, artifacts, links);
        RetrievalControls scopedToCalls = RetrievalControls.defaults();
        RetrievalControls scopedToCallsWithFilter = new RetrievalControls(scopedToCalls.minScore(),
                scopedToCalls.maxResults(), scopedToCalls.maxResponseSize(), scopedToCalls.maxHops(),
                scopedToCalls.maxDepth(), scopedToCalls.bm25MaxCandidates(),
                scopedToCalls.includeLowConfidence(), Set.of("calls"), Set.of());

        FlowExplanationResult offFlag = service.explainFlow(new FlowExplanationQuery(
                "java.class:Entry", scopedToCallsWithFilter, null));
        FlowExplanationResult onFlag = service.explainFlow(new FlowExplanationQuery(
                "java.class:Entry", scopedToCallsWithFilter.withIncludeLexical(true), null));

        assertThat(offFlag.steps()).extracting(FlowStep::artifactId).containsExactly("java.class:Next");
        assertThat(onFlag.steps()).extracting(FlowStep::artifactId).containsExactly("java.class:Next");
    }

    @Test
    void bareUnrestrictedExplainFlowExcludesLexicalByDefaultAndSurfacesItWhenOptedIn()
            throws java.io.IOException {
        List<Artifact> artifacts = List.of(
                artifact("java.class:Entry", "java.class"),
                artifact("java.class:Next", "java.class"),
                artifact("config.property:db.vfs.driver", "config.property"));
        List<Link> withLexical = List.of(
                link("java.class:Entry", "java.class:Next", "calls", Confidence.EXACT),
                link("java.class:Entry", "config.property:db.vfs.driver",
                        "lexical.resolves_config_key", Confidence.HEURISTIC));
        List<Link> withoutLexical = List.of(
                link("java.class:Entry", "java.class:Next", "calls", Confidence.EXACT));

        // Two DISTINCT project roots (see index()'s javadoc note in TraverseLexicalExclusionTest for
        // why sharing one root would make the byte-identity comparison vacuous).
        RetrievalService withLexicalService = index(java.nio.file.Files.createDirectories(
                projectRoot.resolve("with-lexical")), artifacts, withLexical);
        RetrievalService baselineService = index(java.nio.file.Files.createDirectories(
                projectRoot.resolve("baseline")), artifacts, withoutLexical);

        // Unrestricted (empty allowedLinkTypes): byte-identical to the no-lexical graph by default.
        FlowExplanationResult withFlagOff = withLexicalService.explainFlow(
                new FlowExplanationQuery("java.class:Entry", RetrievalControls.defaults(), null));
        FlowExplanationResult baseline = baselineService.explainFlow(
                new FlowExplanationQuery("java.class:Entry", RetrievalControls.defaults(), null));

        assertThat(withFlagOff.steps()).extracting(FlowStep::artifactId)
                .containsExactlyElementsOf(baseline.steps().stream().map(FlowStep::artifactId).toList());
        assertThat(withFlagOff.steps()).extracting(FlowStep::artifactId)
                .doesNotContain("config.property:db.vfs.driver");

        // includeLexical=true surfaces the lexical neighbour.
        FlowExplanationResult withFlagOn = withLexicalService.explainFlow(new FlowExplanationQuery(
                "java.class:Entry", RetrievalControls.defaults().withIncludeLexical(true), null));
        assertThat(withFlagOn.steps()).extracting(FlowStep::artifactId)
                .contains("config.property:db.vfs.driver");
    }

    // ----- Feature 287 REVISE fold (AC-010): direct trace_boundary_flow assertions -----

    /** A synthetic plugin declaring ONLY {@code spring.endpoint} (mirrors production spring-mvc). */
    private static RetrievalPlugin springEntrypointPlugin() {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("trace-lexical-fixture-entrypoints", "0.1.0", List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<EntrypointKindDeclaration> entrypointKinds() {
                return List.of(new EntrypointKindDeclaration("spring.endpoint",
                        List.of("spring.endpoint.handled_by")));
            }
        };
    }

    private static Artifact springEndpoint(String id, String urlPattern) {
        return new Artifact(id, "spring.endpoint", "m", "GET " + urlPattern, id, "s", "s", "src/x.java",
                Map.of("urlPatterns", List.of(urlPattern), "httpMethods", List.of("GET")), "p", "generation-1",
                List.of(new Evidence("p", "src/x.java", 1, 1, "", "f", Confidence.EXACT)));
    }

    /**
     * {@code trace_boundary_flow}'s real entry point: spring.endpoint /widgets → handler java.method →
     * (calls) → callee java.method, PLUS a {@code lexical.resolves_config_key} edge hanging directly off
     * the handler. If {@code traceFromEntrypoint}'s internal forward walk were ever unrestricted (like
     * {@code query_graph}'s pre-fold bug), the lexical target would leak into {@code downstreamCalls}.
     * It never does, for EITHER {@code includeLexical} value, because the internal walk is ALWAYS scoped
     * to {@code allowedLinkTypes={calls}} — a non-empty scope that never even consults the flag.
     */
    @Test
    void traceFromEntrypointNeverCrossesLexicalForEitherFlagValue() {
        List<Artifact> artifacts = List.of(
                springEndpoint("spring.endpoint:WidgetController.get", "/widgets"),
                artifact("java.method:WidgetController.get", "java.method"),
                artifact("java.method:WidgetService.find", "java.method"),
                artifact("config.property:db.vfs.driver", "config.property"));
        List<Link> links = List.of(
                link("spring.endpoint:WidgetController.get", "java.method:WidgetController.get",
                        "spring.endpoint.handled_by", Confidence.EXACT),
                link("java.method:WidgetController.get", "java.method:WidgetService.find", "calls",
                        Confidence.EXACT),
                link("java.method:WidgetController.get", "config.property:db.vfs.driver",
                        "lexical.resolves_config_key", Confidence.HEURISTIC));
        RetrievalService service = index(projectRoot, artifacts, links)
                .withEntrypointKindRegistry(EntrypointKindRegistry.build(List.of(springEntrypointPlugin())));

        EntrypointTraceResult withFlagOff = service.traceFromEntrypoint("/widgets", null,
                RetrievalControls.defaults(), null);
        EntrypointTraceResult withFlagOn = service.traceFromEntrypoint("/widgets", null,
                RetrievalControls.defaults().withIncludeLexical(true), null);

        assertThat(withFlagOff.downstreamCalls()).extracting(TraceHop::artifactId)
                .containsExactly("java.method:WidgetService.find");
        assertThat(withFlagOn.downstreamCalls()).extracting(TraceHop::artifactId)
                .containsExactly("java.method:WidgetService.find");
        assertThat(withFlagOff.downstreamCalls()).extracting(TraceHop::artifactId)
                .doesNotContain("config.property:db.vfs.driver");
        assertThat(withFlagOn.downstreamCalls()).extracting(TraceHop::artifactId)
                .doesNotContain("config.property:db.vfs.driver");
    }
}
