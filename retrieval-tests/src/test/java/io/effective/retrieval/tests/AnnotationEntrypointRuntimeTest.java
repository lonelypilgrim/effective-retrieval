package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.annotationentrypoint.AnnotationEntrypointRetrievalPlugin;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 249 (T034 / US2, C10, C11, SC-004/SC-005) — a profile-declared synthetic annotation
 * ({@code @FixtureEntry}) is recognized as a traceable entrypoint: {@code get_architecture} lists the
 * annotated method among entrypoint anchors (role-fed, no core change) and {@code trace_boundary_flow
 * {entrypoint:<annotated method id>}} resolves the handler over the {@code entrypoint.annotated.handled_by}
 * hop to the underlying {@code java.method} and walks {@code calls} into the downstream service — NOT
 * {@code entrypoint.no_match}/{@code entrypoint.unresolved_handler}. Indexed through the
 * runtime factory so the B1 registry is built from the real plugins and injected.
 *
 * <p>Per M-4 the by-id query path is the US2 contract; this fixture deliberately omits
 * {@code attributeMapping} so the entrypoint has no {@code urlPatterns} and is matched by id/name (a
 * URL-mapped entrypoint is exercised by id in {@link AnnotationEntrypointBoundaryFlowRuntimeTest}).
 */
class AnnotationEntrypointRuntimeTest {

    @TempDir
    Path projectRoot;

    private static final String ENTRY_ID = "entrypoint.annotated:com.acme.OrderResource#list()";

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void writeFixture() throws Exception {
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  annotation-entrypoint:\n"
                        + "    annotations: [FixtureEntry]\n");
        write("src/main/java/com/acme/FixtureEntry.java",
                "package com.acme;\n"
                        + "public @interface FixtureEntry { String path() default \"\"; }\n");
        write("src/main/java/com/acme/OrderResource.java",
                "package com.acme;\n"
                        + "public class OrderResource {\n"
                        + "  private final OrderService service = new OrderService();\n"
                        + "  @FixtureEntry(path=\"/orders\")\n"
                        + "  public String list() { return service.findAll(); }\n"
                        + "}\n");
        write("src/main/java/com/acme/OrderService.java",
                "package com.acme;\n"
                        + "public class OrderService {\n"
                        + "  public String findAll() { return \"orders\"; }\n"
                        + "}\n");
    }

    private RetrievalService indexAndServe() {
        List<io.effective.retrieval.core.api.plugin.RetrievalPlugin> plugins =
                List.of(new JavaSourceRetrievalPlugin(), new AnnotationEntrypointRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        return RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
    }

    @Test
    void annotatedMethodIsAnEntrypointAnchorAndTracesForwardViaSelf() throws Exception {
        writeFixture();
        RetrievalService service = indexAndServe();

        // C10: get_architecture lists the annotated method among entrypoint anchors (role.entry-fed).
        ArchitectureOverview architecture = service.getArchitecture();
        assertThat(architecture.entrypoints().anchors())
                .extracting(ArchitectureOverview.ArchitectureAnchor::id)
                .contains(ENTRY_ID);

        // C11: trace_boundary_flow {entrypoint:<id>} resolves the handler over the handled_by hop and
        // walks calls from the underlying java.method.
        EntrypointTraceResult trace = service.traceFromEntrypoint(ENTRY_ID, null,
                RetrievalControls.defaults(), null);

        assertThat(trace.candidates()).extracting(c -> c.artifactId()).contains(ENTRY_ID);
        var candidate = trace.candidates().stream().filter(c -> c.artifactId().equals(ENTRY_ID))
                .findFirst().orElseThrow();
        assertThat(candidate.handler()).isNotNull();
        // Post-impl H1: the handler is the underlying java.method, reached over entrypoint.annotated.handled_by.
        assertThat(candidate.handler().artifactId())
                .isEqualTo("java.method:com.acme.OrderResource#list()");
        assertThat(candidate.handler().linkType()).isEqualTo("entrypoint.annotated.handled_by");
        assertThat(trace.downstreamCalls()).extracting(TraceHop::artifactId)
                .anyMatch(id -> id.contains("OrderService") && id.contains("findAll"));
        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("entrypoint.no_match", "entrypoint.unresolved_handler");
    }

    /**
     * Feature 249 (post-impl H1) — the entrypoint→handler bridge must NOT pollute the shared {@code calls}
     * edge. The bridge uses the plugin-owned {@code entrypoint.annotated.handled_by} link, so an ordinary
     * {@code java.method} that an annotation entrypoint targets must NOT see the {@code entrypoint.annotated}
     * node as a reverse-{@code calls} dependent: in {@code impact}'s (kind-unfiltered) reverse traversal the
     * entrypoint must NEVER be reached over a {@code calls} edge. (It still appears once, honestly attributed
     * to its own {@code entrypoint.annotated.handled_by} link — that is the handler-resolution edge, not a
     * fake caller; what is fixed is the {@code calls}-edge overload that previously made it indistinguishable
     * from a real method-to-method caller and inflated the global {@code calls} count / reverse-{@code calls}
     * filtered consumers.) Reproduce-then-fix: on the old {@code calls} bridge the entrypoint is reached over
     * a {@code calls} edge and this FAILS; with the dedicated link type no {@code calls} hop reaches it.
     */
    @Test
    void annotationEntrypointDoesNotPolluteReverseCallsOfItsHandlerMethod() throws Exception {
        writeFixture();
        RetrievalService service = indexAndServe();

        String handlerMethodId = "java.method:com.acme.OrderResource#list()";

        var entrypointCallsHops = service.impact(handlerMethodId).impacted().stream()
                .filter(h -> h.artifactId().startsWith("entrypoint.annotated:"))
                .filter(h -> "calls".equals(h.linkType()))
                .toList();
        // The annotation-entrypoint must NOT be reached as a reverse-calls dependent of the java.method
        // (the calls-edge pollution). On the old bridge this set is non-empty (the calls edge); now empty.
        assertThat(entrypointCallsHops).isEmpty();

        // Honest by-construction check: the only edge from the entrypoint to its handler method is the
        // dedicated namespaced bridge link, never a calls edge.
        var entrypointHops = service.impact(handlerMethodId).impacted().stream()
                .filter(h -> h.artifactId().equals(ENTRY_ID))
                .toList();
        assertThat(entrypointHops).allSatisfy(h ->
                assertThat(h.linkType()).isEqualTo("entrypoint.annotated.handled_by"));
    }
}
