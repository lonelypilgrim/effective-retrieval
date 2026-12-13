package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.entrypointxml.EntrypointXmlRetrievalPlugin;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 262 (T070, FR-003b) — the cross-file {@code entrypoint.profile.ambiguous_service} guard surfaced
 * end-to-end through the real IndexingCoordinator: the same service name declared in TWO services files,
 * invoked by one route → exactly ONE {@code invokes_service} join (to the lowest-id service entrypoint) AND
 * an index-time {@code entrypoint.profile.ambiguous_service} WARN naming both. (The unit-level behavior is
 * gated in EntrypointXmlInvokesServiceLinkExtractorTest; this is the e2e diagnostic surfacing.)
 */
class EntrypointServiceChainAmbiguousRuntimeTest {

    @TempDir
    Path projectRoot;

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    @Test
    void crossFileSameServiceNameYieldsOneJoinPlusAmbiguousServiceWarn() throws Exception {
        // Two services.xml in DIFFERENT dirs each declaring a service named `dupSvc`.
        write("a/services.xml",
                "<services>\n  <service name=\"dupSvc\" engine=\"entity-auto\" "
                        + "default-entity-name=\"A\"/>\n</services>\n");
        write("z/services.xml",
                "<services>\n  <service name=\"dupSvc\" engine=\"entity-auto\" "
                        + "default-entity-name=\"Z\"/>\n</services>\n");
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/dup\" method=\"get\">\n"
                        + "    <event type=\"service\" invoke=\"dupSvc\"/>\n"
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

        List<RetrievalPlugin> plugins =
                List.of(new JavaSourceRetrievalPlugin(), new EntrypointXmlRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);

        String routeId = "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/dup+get";
        String lowestServiceId = "entrypoint.profile.service:a/services.xml#dupSvc";
        String otherServiceId = "entrypoint.profile.service:z/services.xml#dupSvc";

        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        // Exactly ONE join, to the lowest-id service (deterministic primary).
        List<String> joins = new java.util.ArrayList<>();
        for (io.effective.retrieval.core.api.model.Link l : snapshot.linksFrom(routeId)) {
            if (l.type().equals("entrypoint.profile.service_route.invokes_service")) {
                joins.add(l.targetId());
            }
        }
        assertThat(joins).containsExactly(lowestServiceId);

        // The index-time WARN names the route, the name, and BOTH service entrypoints.
        IndexingManifest manifest = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(projectRoot)).orElseThrow();
        List<Diagnostic> ambiguous = manifest.diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.profile.ambiguous_service")).toList();
        assertThat(ambiguous).singleElement().satisfies(d -> {
            assertThat(d.severity().name()).isEqualTo("WARN");
            assertThat(d.message()).contains("dupSvc").contains(lowestServiceId).contains(otherServiceId);
            assertThat(d.affectedArtifactIds()).containsExactlyInAnyOrder(lowestServiceId, otherServiceId);
            assertThat(d.details()).containsEntry("primary", lowestServiceId);
        });
    }
}
