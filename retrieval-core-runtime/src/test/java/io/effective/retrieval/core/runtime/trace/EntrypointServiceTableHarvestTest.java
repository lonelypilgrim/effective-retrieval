package io.effective.retrieval.core.runtime.trace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 263 (T013, US1/US3, FR-004) — the ADDITIVE read-model harvest: in the {@code primary == null}
 * typed-terminal branch (a non-Java service entrypoint with no {@code java.method} handler), the read model
 * harvests {@code writes}→{@code db.table} links OFF the deepest reached artifact (the service entrypoint)
 * into the {@code tables} segment. A service WITHOUT such a link → empty {@code tables} (byte-identical 262).
 * The existing Java-handler path ({@code harvestDirectTables}) is untouched.
 */
class EntrypointServiceTableHarvestTest {

    private static final String GENERATION = "fixture-generation";
    private static final String SERVICE_KIND = "entrypoint.profile.service";
    private static final String SERVICE_TERMINAL = "entrypoint.profile.service.handled_by";

    @TempDir
    Path projectRoot;

    private static final String SERVICE_ID =
            "entrypoint.profile.service:framework/services.xml#createFoo";
    private static final String TABLE_ID = "db.table:catalog=@missing;schema=@missing;table=u:FOO";

    /** An entity-auto service entrypoint (engine field, declaredTarget, NO java handler). */
    private static Artifact entityAutoService(String name) {
        String id = "entrypoint.profile.service:framework/services.xml#" + name;
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("architecturalRole", "role.entry");
        fields.put("engine", "entity-auto");
        fields.put("declaredTarget", "Foo");
        Evidence ev = new Evidence("entrypoint-xml", "framework/services.xml", 4, 6, "", "matched service",
                Confidence.INFERRED);
        return new Artifact(id, SERVICE_KIND, "root", name, "framework/services.xml#" + name,
                "service " + name, "search " + name + " createFoo", "framework/services.xml:L4", fields,
                "entrypoint-xml", GENERATION, List.of(ev));
    }

    private static Artifact dbTable() {
        Evidence ev = new Evidence("ofbiz-entity", "entitydef/entitymodel.xml", 2, 4, "", "modeled FOO",
                Confidence.INFERRED);
        return new Artifact(TABLE_ID, "db.table", "root", "FOO", "FOO", "table FOO", "search FOO table",
                "entitydef/entitymodel.xml:L2", Map.of(), "ofbiz-entity", GENERATION, List.of(ev));
    }

    private static Link writesLink() {
        Evidence ev = new Evidence("entrypoint-xml", "framework/services.xml", 4, 6, "",
                "entity-auto write on Foo", Confidence.INFERRED);
        return new Link(SERVICE_ID + ":writes:" + TABLE_ID, SERVICE_ID, TABLE_ID, "writes",
                Confidence.INFERRED, "entity-auto write on Foo", Map.of(), "entrypoint-xml", GENERATION,
                List.of(ev));
    }

    private RetrievalService wire(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GENERATION);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GENERATION, GENERATION, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GENERATION, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-06-19T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot)
                .withEntrypointKindRegistry(EntrypointKindRegistry.build(List.of(serviceKindPlugin())));
    }

    /** A synthetic plugin declaring the entrypoint.profile.service kind (single-hop java terminal). */
    private static RetrievalPlugin serviceKindPlugin() {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("trace-fixture-service", "0.1.0", List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<EntrypointKindDeclaration> entrypointKinds() {
                return List.of(new EntrypointKindDeclaration(SERVICE_KIND, List.of(SERVICE_TERMINAL), true));
            }
        };
    }

    @Test
    void entityAutoServiceWithWritesLinkPopulatesTablesOffTheEntrypointTerminal() {
        RetrievalService service = wire(
                List.of(entityAutoService("createFoo"), dbTable()), List.of(writesLink()));

        EntrypointTraceResult result = service.traceFromEntrypoint("createFoo", null,
                RetrievalControls.defaults(), null);

        // The service has NO java handler → primary == null (typed-terminal branch).
        assertThat(result.candidates()).anySatisfy(c -> {
            assertThat(c.artifactId()).isEqualTo(SERVICE_ID);
            assertThat(c.handler()).isNull();
        });
        // FR-004: the db.table is harvested off the entrypoint terminal into the tables segment.
        assertThat(result.tables()).extracting(TraceHop::artifactId).containsExactly(TABLE_ID);
        TraceHop table = result.tables().get(0);
        assertThat(table.linkType()).isEqualTo("writes");
        assertThat(table.confidence()).isEqualTo(Confidence.INFERRED); // band carried verbatim.
        assertThat(table.reason()).isEqualTo("entity-auto write on Foo");
        // FR-006: the 262 typed terminal is retained alongside the populated tables segment.
        Diagnostic unresolved = result.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.unresolved_handler")).findFirst().orElseThrow();
        assertThat(unresolved.details()).containsEntry("engine", "entity-auto");
        assertThat(unresolved.details()).containsEntry("declaredTarget", "Foo");
    }

    @Test
    void entityAutoServiceWithoutWritesLinkHasEmptyTables() {
        // No writes link off the service → empty tables (byte-identical 262: the typed terminal only).
        RetrievalService service = wire(List.of(entityAutoService("createFoo"), dbTable()), List.of());

        EntrypointTraceResult result = service.traceFromEntrypoint("createFoo", null,
                RetrievalControls.defaults(), null);

        assertThat(result.tables()).isEmpty();
        // The typed terminal is still emitted (the dead-end is honest, not silent).
        assertThat(result.envelope().diagnostics()).extracting(Diagnostic::code)
                .contains("entrypoint.unresolved_handler");
    }

    @Test
    void writesLinkToUnindexedTableIsNotHarvested() {
        // A writes link whose target db.table is NOT indexed must not appear in the tables segment (the
        // harvest only surfaces reachable, present db.table nodes — no dangling table hop).
        Link dangling = new Link(SERVICE_ID + ":writes:db.table:catalog=@missing;schema=@missing;table=u:GHOST",
                SERVICE_ID, "db.table:catalog=@missing;schema=@missing;table=u:GHOST", "writes",
                Confidence.INFERRED, "entity-auto write on Ghost", Map.of(), "entrypoint-xml", GENERATION,
                List.of(new Evidence("entrypoint-xml", "framework/services.xml", 4, 6, "",
                        "entity-auto write on Ghost", Confidence.INFERRED)));
        RetrievalService service = wire(List.of(entityAutoService("createFoo")), List.of(dangling));

        EntrypointTraceResult result = service.traceFromEntrypoint("createFoo", null,
                RetrievalControls.defaults(), null);

        assertThat(result.tables()).isEmpty();
    }
}
