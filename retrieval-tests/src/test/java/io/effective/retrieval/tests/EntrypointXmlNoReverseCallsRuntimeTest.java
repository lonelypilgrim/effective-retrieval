package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseQuery;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.entrypointxml.EntrypointXmlRetrievalPlugin;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 261 (T061, US4 / FR-010, C11a) — the XML entrypoint→handler bridge must NOT pollute the shared
 * {@code calls} edge. The bridge uses the plugin-owned {@code entrypoint.profile.handled_by} link, so the
 * handler {@code java.method} must NEVER see the {@code entrypoint.profile} node as a reverse-{@code calls}
 * dependent: in {@code impact}'s (kind-unfiltered) reverse traversal the entrypoint must NEVER be reached
 * over a {@code calls} edge — the only entrypoint→handler edge is {@code entrypoint.profile.handled_by}.
 * Mirrors {@code AnnotationEntrypointRuntimeTest.annotationEntrypointDoesNotPolluteReverseCallsOfItsHandlerMethod}.
 */
class EntrypointXmlNoReverseCallsRuntimeTest {

    @TempDir
    Path projectRoot;

    private static final String ENTRY_ID =
            "entrypoint.profile:webapp/WEB-INF/controller.xml#/users+get";
    private static final String HANDLER_METHOD_ID = "java.method:com.acme.Users#list()";

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private RetrievalService indexAndServe() {
        List<RetrievalPlugin> plugins =
                List.of(new JavaSourceRetrievalPlugin(), new EntrypointXmlRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
        // traverse() requires a FRESH wired generation; load the just-built stored index so the
        // reverse-traverse consumer below sees the persisted snapshot (impact tolerates the unloaded path).
        service.loadStoredIndex(projectRoot);
        return service;
    }

    @Test
    void xmlEntrypointDoesNotPolluteReverseCallsOfItsHandlerMethod() throws Exception {
        write("src/main/java/com/acme/Users.java",
                "package com.acme;\n"
                        + "public class Users {\n"
                        + "  private final UserService service = new UserService();\n"
                        + "  public String list() { return service.findAll(); }\n"
                        + "}\n");
        write("src/main/java/com/acme/UserService.java",
                "package com.acme;\n"
                        + "public class UserService { public String findAll() { return \"\"; } }\n");
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/users\" method=\"get\">\n"
                        + "    <event type=\"java\" path=\"com.acme.Users\" invoke=\"list\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - name: ofbiz.controller\n"
                        + "        files: [\"**/WEB-INF/controller.xml\"]\n"
                        + "        element: request-map\n"
                        + "        idAttributes: [uri, method]\n"
                        + "        urlAttribute: uri\n"
                        + "        handler:\n"
                        + "          childElement: event\n"
                        + "          where: { type: java }\n"
                        + "          classAttribute: path\n"
                        + "          methodAttribute: invoke\n");
        RetrievalService service = indexAndServe();

        // The entrypoint must NOT be reached as a reverse-calls dependent of the handler java.method.
        var entrypointCallsHops = service.impact(HANDLER_METHOD_ID).impacted().stream()
                .filter(h -> h.artifactId().startsWith("entrypoint.profile:"))
                .filter(h -> "calls".equals(h.linkType()))
                .toList();
        assertThat(entrypointCallsHops).isEmpty();

        // Honest by-construction check: any edge from the entrypoint to its handler is the dedicated
        // namespaced bridge link, never a calls edge.
        var entrypointHops = service.impact(HANDLER_METHOD_ID).impacted().stream()
                .filter(h -> h.artifactId().equals(ENTRY_ID))
                .toList();
        assertThat(entrypointHops).allSatisfy(h ->
                assertThat(h.linkType()).isEqualTo("entrypoint.profile.handled_by"));

        // (a) A SECOND reverse-calls consumer beyond impact: reverse traverse over the calls edge from the
        // handler must NEVER reach the entrypoint — the only entrypoint→handler edge is the dedicated bridge,
        // not a calls edge (mirrors the C11a no-reverse-calls-pollution contract for a different consumer).
        TraverseResult reverseCalls = service.traverse(new TraverseQuery(
                HANDLER_METHOD_ID, ENTRY_ID, 5, 50, Set.of("calls"), TraverseDirection.REVERSE));
        assertThat(reverseCalls.paths()).isEmpty();

        // (b) Non-vacuous POSITIVE: the entrypoint IS reachable from the handler via the dedicated
        // entrypoint.profile.handled_by bridge (reverse traverse over that link type) — so the negative
        // calls-edge branch above is not vacuously empty (the edge genuinely exists, just not as calls).
        TraverseResult reverseBridge = service.traverse(new TraverseQuery(
                HANDLER_METHOD_ID, ENTRY_ID, 5, 50, Set.of("entrypoint.profile.handled_by"),
                TraverseDirection.REVERSE));
        assertThat(reverseBridge.paths()).isNotEmpty();
        assertThat(reverseBridge.paths()).anySatisfy(p -> {
            assertThat(p.artifactIds()).contains(ENTRY_ID);
            assertThat(p.linkTypes()).containsOnly("entrypoint.profile.handled_by");
        });
    }
}
