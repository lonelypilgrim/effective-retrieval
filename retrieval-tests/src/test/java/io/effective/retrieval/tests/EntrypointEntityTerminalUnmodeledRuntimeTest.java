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
 * Feature 263 (T030, US2, FR-001/FR-006) — the honest not-modeled miss: an {@code entity-auto} service whose
 * {@code default-entity-name} names an entity ER does NOT model as a {@code db.table} (the entitymodel here
 * models a DIFFERENT entity) mints NO {@code writes} link (non-dangling guard), the {@code tables} segment is
 * empty, and the 262 typed {@code unresolved_handler} (engine + declaredTarget) is retained — never a silent
 * empty, never a dangling link.
 */
class EntrypointEntityTerminalUnmodeledRuntimeTest {

    @TempDir
    Path projectRoot;

    private static final String ENTITY_SERVICE_ID =
            "entrypoint.profile.service:framework/services.xml#createBar";
    private static final String BAR_TABLE_ID = "db.table:catalog=@missing;schema=@missing;table=u:BAR";

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void writeFixture() throws Exception {
        // The entitymodel models ONLY "Foo" (table FOO). The service's declaredTarget is "Bar" — un-modeled.
        write("entitydef/entitymodel.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<entitymodel>\n"
                        + "  <entity entity-name=\"Foo\">\n"
                        + "    <field name=\"fooId\" type=\"id\"/>\n"
                        + "  </entity>\n"
                        + "</entitymodel>\n");
        write("framework/services.xml",
                "<services>\n"
                        + "  <service name=\"createBar\" engine=\"entity-auto\" "
                        + "default-entity-name=\"Bar\" invoke=\"create\"/>\n"
                        + "</services>\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - kind: entrypoint.profile.service\n"
                        + "        name: ofbiz.service\n"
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
    void unmodeledEntityMintsNoLinkEmptyTablesTypedTerminalRetained() throws Exception {
        writeFixture();
        RetrievalService service = indexAndServe();

        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        // No writes link minted (Bar has no indexed db.table) and the BAR table was never indexed (non-dangling).
        assertThat(linkTargets(snapshot, ENTITY_SERVICE_ID, "writes")).isEmpty();
        assertThat(snapshot.artifact(BAR_TABLE_ID)).isEmpty();

        EntrypointTraceResult trace = service.traceFromEntrypoint("createBar", null,
                RetrievalControls.defaults(), null);

        EntrypointCandidate svc = trace.candidates().stream()
                .filter(c -> c.artifactId().equals(ENTITY_SERVICE_ID)).findFirst().orElseThrow();
        assertThat(svc.handler()).isNull();
        // Empty tables (no silent loss is asserted by the retained typed terminal below).
        assertThat(trace.tables()).isEmpty();
        // The 262 typed terminal is retained — honest, not silent.
        Diagnostic unresolved = trace.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.unresolved_handler")).findFirst().orElseThrow();
        assertThat(unresolved.details()).containsEntry("engine", "entity-auto");
        assertThat(unresolved.details()).containsEntry("declaredTarget", "Bar");
    }
}
