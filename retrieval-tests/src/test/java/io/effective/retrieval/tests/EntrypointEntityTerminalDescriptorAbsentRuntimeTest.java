package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.entrypointxml.EntrypointXmlRetrievalPlugin;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.ofbiz.OfbizRetrievalPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 263 (T040, US3 / FR-003 negative, SC-004) — the descriptor-ABSENT proof: with the 263 plugin code
 * present (and ofbiz-entity modeling the entity as a db.table) but the service rule carrying NO
 * {@code persistenceTerminal} descriptor, NO {@code writes} link is minted and the trace is byte-identical to
 * 262 — the typed {@code unresolved_handler} only, an EMPTY {@code tables} segment. This guards that the new
 * minting + harvest fire ONLY on the opt-in descriptor (additive, not default-on).
 */
class EntrypointEntityTerminalDescriptorAbsentRuntimeTest {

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
        // The entity IS modeled (FOO db.table indexed by ofbiz-entity) — only the persistenceTerminal
        // descriptor is omitted, so 263 must NOT mint a writes link (proves opt-in, not entity-presence).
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
                        + "          methodAttribute: invoke\n");
        // NOTE: NO persistenceTerminal block above.
    }

    private RetrievalService indexAndServe() {
        List<RetrievalPlugin> plugins = List.of(new JavaSourceRetrievalPlugin(),
                new EntrypointXmlRetrievalPlugin(), new OfbizRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        return RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
    }

    private static List<String> linkTargets(GraphSnapshot snapshot, String sourceId, String type) {
        List<String> targets = new java.util.ArrayList<>();
        for (io.effective.retrieval.core.api.model.Link l : snapshot.linksFrom(sourceId)) {
            if (l.type().equals(type)) {
                targets.add(l.targetId());
            }
        }
        return targets;
    }

    @Test
    void descriptorAbsentMintsNoWritesLinkAndTablesStayEmpty() throws Exception {
        writeFixture();
        RetrievalService service = indexAndServe();

        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        // The db.table IS indexed (the entity is modeled)...
        assertThat(snapshot.artifact(FOO_TABLE_ID)).isPresent();
        // ...but NO writes link is minted from the service (descriptor absent → opt-out).
        assertThat(linkTargets(snapshot, SERVICE_ID, "writes")).isEmpty();

        // The trace is byte-identical 262: typed terminal only, empty tables.
        EntrypointTraceResult trace = service.traceFromEntrypoint("createFoo", null,
                RetrievalControls.defaults(), null);
        EntrypointCandidate svc = trace.candidates().stream()
                .filter(c -> c.artifactId().equals(SERVICE_ID)).findFirst().orElseThrow();
        assertThat(svc.handler()).isNull();
        assertThat(trace.tables()).isEmpty();
        Diagnostic unresolved = trace.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.unresolved_handler")).findFirst().orElseThrow();
        assertThat(unresolved.details()).containsEntry("engine", "entity-auto");
        assertThat(unresolved.details()).containsEntry("declaredTarget", "Foo");
    }
}
