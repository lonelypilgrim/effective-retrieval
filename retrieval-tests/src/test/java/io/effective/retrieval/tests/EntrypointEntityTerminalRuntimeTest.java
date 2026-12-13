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
import io.effective.retrieval.core.runtime.trace.TraceHop;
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
 * Feature 263 (T023, US1, FR-001/FR-004/FR-006) — end-to-end through the REAL IndexingCoordinator with
 * JavaSource + entrypoint-xml + ofbiz-entity: an {@code entity-auto} service whose {@code default-entity-name}
 * is an entity ofbiz-entity models as a {@code db.table} (FOO) mints a {@code writes} link service→db.table,
 * and {@code trace_boundary_flow} (directly on the service AND via a route→service join) populates the
 * {@code tables} segment with that {@code db.table} over {@code writes}, while RETAINING the 262 typed
 * {@code unresolved_handler} (engine=entity-auto + declaredTarget=Foo).
 */
class EntrypointEntityTerminalRuntimeTest {

    @TempDir
    Path projectRoot;

    private static final String ENTITY_SERVICE_ID =
            "entrypoint.profile.service:framework/services.xml#createFoo";
    private static final String ENTITY_ROUTE_ID =
            "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/createFoo+get";
    private static final String FOO_TABLE_ID = "db.table:catalog=@missing;schema=@missing;table=u:FOO";

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    /** Fixture: an entity-auto service + its modeled entity (db.table FOO) + a route + the profile rules. */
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
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/createFoo\" method=\"get\">\n"
                        + "    <event type=\"service\" invoke=\"createFoo\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - kind: entrypoint.profile.service_route\n"
                        + "        name: ofbiz.controller.service\n"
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

    private static EntrypointCandidate candidateById(EntrypointTraceResult trace, String id) {
        return trace.candidates().stream().filter(c -> c.artifactId().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("no candidate " + id + " in "
                        + trace.candidates().stream().map(EntrypointCandidate::artifactId).toList()));
    }

    @Test
    void writesLinkMintedFromEntityAutoServiceToModeledTable() throws Exception {
        writeFixture();
        indexAndServe();

        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        // Exactly one writes link from the service entrypoint to the FOO db.table (non-dangling, the table is
        // indexed by ofbiz-entity), and the db.table node exists.
        assertThat(linkTargets(snapshot, ENTITY_SERVICE_ID, "writes")).containsExactly(FOO_TABLE_ID);
        assertThat(snapshot.artifact(FOO_TABLE_ID)).isPresent();
        // No calls edge from the service (C11a).
        assertThat(linkTargets(snapshot, ENTITY_SERVICE_ID, "calls")).isEmpty();
    }

    @Test
    void directTraceOnEntityAutoServiceReachesTableAndRetainsTypedTerminal() throws Exception {
        writeFixture();
        RetrievalService service = indexAndServe();

        EntrypointTraceResult trace = service.traceFromEntrypoint("createFoo", null,
                RetrievalControls.defaults(), null);

        // FR-006: no java handler → the typed unresolved_handler is retained (engine + declaredTarget).
        EntrypointCandidate svc = candidateById(trace, ENTITY_SERVICE_ID);
        assertThat(svc.handler()).isNull();
        Diagnostic unresolved = trace.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.unresolved_handler")).findFirst().orElseThrow();
        assertThat(unresolved.details()).containsEntry("engine", "entity-auto");
        assertThat(unresolved.details()).containsEntry("declaredTarget", "Foo");
        // US1: the tables segment is populated with the FOO db.table over `writes`.
        assertThat(trace.tables()).extracting(TraceHop::artifactId).containsExactly(FOO_TABLE_ID);
        assertThat(trace.tables().get(0).linkType()).isEqualTo("writes");
        assertThat(trace.tables().get(0).reason()).isEqualTo("entity-auto write on Foo");
    }

    @Test
    void routeToServiceToTablePopulatesTheRouteTablesSegment() throws Exception {
        writeFixture();
        RetrievalService service = indexAndServe();

        // A route that invokes the entity-auto service (262 join) → the URL->persistence trace: the route's
        // tables segment is populated with FOO's db.table (harvested off the deepest reached SERVICE terminal).
        EntrypointTraceResult trace = service.traceFromEntrypoint("/createFoo", null,
                RetrievalControls.defaults(), null);

        EntrypointCandidate route = candidateById(trace, ENTITY_ROUTE_ID);
        assertThat(route.handler()).isNull();
        // The join link reaches the service (262), and the tables segment carries FOO (263).
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        assertThat(linkTargets(snapshot, ENTITY_ROUTE_ID,
                "entrypoint.profile.service_route.invokes_service")).containsExactly(ENTITY_SERVICE_ID);
        assertThat(trace.tables()).extracting(TraceHop::artifactId).containsExactly(FOO_TABLE_ID);
        assertThat(trace.tables().get(0).linkType()).isEqualTo("writes");
        // The typed terminal is attributed to the SERVICE entrypoint reached via the join.
        Diagnostic unresolved = trace.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.unresolved_handler")).findFirst().orElseThrow();
        assertThat(unresolved.details()).containsEntry("resolvedEntrypoint", ENTITY_SERVICE_ID);
        assertThat(unresolved.details()).containsEntry("declaredTarget", "Foo");
    }
}
