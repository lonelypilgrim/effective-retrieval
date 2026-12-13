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
import io.effective.retrieval.plugin.ofbiz.OfbizRetrievalPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 263 (T041, US3 / FR-008, C11a) — the new entity-auto {@code writes} link (service entrypoint →
 * db.table) must NOT pollute the shared {@code calls} edge. Mirrors 262's no-reverse-calls test for the new
 * link type: reverse-{@code calls} from the {@code db.table} never reaches the service entrypoint; the only
 * service→table edge is {@code writes}; positive reachability over {@code writes} (non-vacuous).
 */
class EntrypointEntityTerminalNoReverseCallsRuntimeTest {

    @TempDir
    Path projectRoot;

    private static final String SERVICE_ID =
            "entrypoint.profile.service:framework/services.xml#createFoo";
    private static final String FOO_TABLE_ID = "db.table:catalog=@missing;schema=@missing;table=u:FOO";

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void writeFixture() throws Exception {
        write("entitydef/entitymodel.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<entitymodel>\n"
                        + "  <entity entity-name=\"Foo\">\n"
                        + "    <field name=\"fooId\" type=\"id\"/>\n"
                        + "  </entity>\n"
                        + "</entitymodel>\n");
        write("framework/services.xml",
                "<services>\n"
                        + "  <service name=\"createFoo\" engine=\"entity-auto\" "
                        + "default-entity-name=\"Foo\" invoke=\"create\"/>\n"
                        + "</services>\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - kind: entrypoint.profile.service\n"
                        + "        files: [\"**/services.xml\"]\n"
                        + "        element: service\n"
                        + "        idAttributes: [name]\n"
                        + "        engineAttribute: engine\n"
                        + "        declaredTargetAttributes: [default-entity-name, location]\n"
                        + "        handler:\n"
                        + "          where: { engine: java }\n"
                        + "          classAttribute: location\n"
                        + "          methodAttribute: invoke\n"
                        + "        persistenceTerminal:\n"
                        + "          engine: entity-auto\n"
                        + "          linkType: writes\n");
    }

    private RetrievalService indexAndServe() {
        List<RetrievalPlugin> plugins = List.of(new JavaSourceRetrievalPlugin(),
                new EntrypointXmlRetrievalPlugin(), new OfbizRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
        service.loadStoredIndex(projectRoot);
        return service;
    }

    @Test
    void writesLinkDoesNotPolluteReverseCallsFromTheTable() throws Exception {
        writeFixture();
        RetrievalService service = indexAndServe();

        // No profile entrypoint is a reverse-calls dependent of the table.
        var entrypointCallsHops = service.impact(FOO_TABLE_ID).impacted().stream()
                .filter(h -> h.artifactId().startsWith("entrypoint.profile"))
                .filter(h -> "calls".equals(h.linkType()))
                .toList();
        assertThat(entrypointCallsHops).isEmpty();

        // Reverse traverse over `calls` from the table must NEVER reach the service entrypoint.
        TraverseResult reverseCalls = service.traverse(new TraverseQuery(
                FOO_TABLE_ID, SERVICE_ID, 5, 50, Set.of("calls"), TraverseDirection.REVERSE));
        assertThat(reverseCalls.paths()).isEmpty();

        // POSITIVE (non-vacuous): the service IS reachable from the table over the `writes` edge — the edge
        // genuinely exists, just not as `calls`.
        TraverseResult reverseWrites = service.traverse(new TraverseQuery(
                FOO_TABLE_ID, SERVICE_ID, 5, 50, Set.of("writes"), TraverseDirection.REVERSE));
        assertThat(reverseWrites.paths()).isNotEmpty();
        assertThat(reverseWrites.paths()).anySatisfy(p -> {
            assertThat(p.artifactIds()).contains(SERVICE_ID);
            assertThat(p.linkTypes()).containsOnly("writes");
        });
    }
}
