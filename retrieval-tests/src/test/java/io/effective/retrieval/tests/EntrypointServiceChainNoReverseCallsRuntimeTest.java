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
 * Feature 262 (T061, US4 / FR-010, C11a) — neither the new {@code invokes_service} JOIN link
 * (route→service) nor the service terminal {@code entrypoint.profile.service.handled_by} link may pollute
 * the shared {@code calls} edge. Mirrors 261's {@code EntrypointXmlNoReverseCallsRuntimeTest} for BOTH new
 * link types: reverse-{@code calls} from the java handler never reaches any profile entrypoint; the route is
 * reachable from the service ONLY over {@code invokes_service}, and the service from the java method ONLY
 * over {@code entrypoint.profile.service.handled_by} (positive reachability, non-vacuous).
 */
class EntrypointServiceChainNoReverseCallsRuntimeTest {

    @TempDir
    Path projectRoot;

    private static final String ROUTE_ID =
            "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/createBar+get";
    private static final String SERVICE_ID =
            "entrypoint.profile.service:framework/services.xml#createBar";
    private static final String HANDLER_METHOD_ID = "java.method:com.x.BarService#create()";

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void writeFixture() throws Exception {
        write("src/main/java/com/x/BarService.java",
                "package com.x;\n"
                        + "public class BarService { public String create() { return \"ok\"; } }\n");
        write("framework/services.xml",
                "<services>\n"
                        + "  <service name=\"createBar\" engine=\"java\" "
                        + "location=\"com.x.BarService\" invoke=\"create\"/>\n"
                        + "</services>\n");
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/createBar\" method=\"get\">\n"
                        + "    <event type=\"service\" invoke=\"createBar\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - kind: entrypoint.profile.service_route\n"
                        + "        files: [\"**/WEB-INF/controller.xml\"]\n"
                        + "        element: request-map\n"
                        + "        idAttributes: [uri, method]\n"
                        + "        urlAttribute: uri\n"
                        + "        join:\n"
                        + "          childElement: event\n"
                        + "          where: { type: [service, service-multi] }\n"
                        + "          nameAttribute: invoke\n"
                        + "          targetKind: entrypoint.profile.service\n"
                        + "      - kind: entrypoint.profile.service\n"
                        + "        files: [\"**/services.xml\"]\n"
                        + "        element: service\n"
                        + "        idAttributes: [name]\n"
                        + "        engineAttribute: engine\n"
                        + "        declaredTargetAttributes: [default-entity-name, location]\n"
                        + "        handler:\n"
                        + "          where: { engine: java }\n"
                        + "          classAttribute: location\n"
                        + "          methodAttribute: invoke\n");
    }

    private RetrievalService indexAndServe() {
        List<RetrievalPlugin> plugins =
                List.of(new JavaSourceRetrievalPlugin(), new EntrypointXmlRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
        service.loadStoredIndex(projectRoot);
        return service;
    }

    @Test
    void neitherNewLinkPollutesReverseCallsOfTheHandlerMethod() throws Exception {
        writeFixture();
        RetrievalService service = indexAndServe();

        // No profile entrypoint is a reverse-calls dependent of the handler method.
        var entrypointCallsHops = service.impact(HANDLER_METHOD_ID).impacted().stream()
                .filter(h -> h.artifactId().startsWith("entrypoint.profile"))
                .filter(h -> "calls".equals(h.linkType()))
                .toList();
        assertThat(entrypointCallsHops).isEmpty();

        // Reverse traverse over `calls` from the handler must NEVER reach the service or the route.
        TraverseResult reverseCallsToService = service.traverse(new TraverseQuery(
                HANDLER_METHOD_ID, SERVICE_ID, 5, 50, Set.of("calls"), TraverseDirection.REVERSE));
        assertThat(reverseCallsToService.paths()).isEmpty();
        TraverseResult reverseCallsToRoute = service.traverse(new TraverseQuery(
                HANDLER_METHOD_ID, ROUTE_ID, 5, 50, Set.of("calls"), TraverseDirection.REVERSE));
        assertThat(reverseCallsToRoute.paths()).isEmpty();

        // POSITIVE (non-vacuous): the service IS reachable from the handler over the service terminal link,
        // and the route over the join link — the edges genuinely exist, just not as `calls`.
        TraverseResult serviceBridge = service.traverse(new TraverseQuery(
                HANDLER_METHOD_ID, SERVICE_ID, 5, 50,
                Set.of("entrypoint.profile.service.handled_by"), TraverseDirection.REVERSE));
        assertThat(serviceBridge.paths()).isNotEmpty();
        assertThat(serviceBridge.paths()).anySatisfy(p -> {
            assertThat(p.artifactIds()).contains(SERVICE_ID);
            assertThat(p.linkTypes()).containsOnly("entrypoint.profile.service.handled_by");
        });

        TraverseResult routeBridge = service.traverse(new TraverseQuery(
                SERVICE_ID, ROUTE_ID, 5, 50,
                Set.of("entrypoint.profile.service_route.invokes_service"), TraverseDirection.REVERSE));
        assertThat(routeBridge.paths()).isNotEmpty();
        assertThat(routeBridge.paths()).anySatisfy(p -> {
            assertThat(p.artifactIds()).contains(ROUTE_ID);
            assertThat(p.linkTypes()).containsOnly("entrypoint.profile.service_route.invokes_service");
        });
    }
}
