package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 263 (T012, US1, FR-001/FR-002/FR-009, C11a) — the entity-auto {@code writes} link extractor: for an
 * {@code entrypoint.profile.service} artifact whose {@code engine} equals the configured persistence engine
 * ({@code entity-auto}) and which carries a {@code declaredTarget} (the entity name), mint EXACTLY one
 * {@code writes} link service→{@code db.table} — only when that {@code db.table} is indexed (non-dangling),
 * NOT a {@code calls} edge, with full evidence (producer/path/range/INFERRED/reason naming the entity, the
 * reason NOT embedding any CRUD verb). Un-modeled entity / non-entity-auto engine / no descriptor → ZERO link.
 */
class EntrypointXmlWritesTableLinkExtractorTest {

    private static final String PERSIST_ENGINE = "entity-auto";
    private static final String LINK_TYPE = "writes";

    private final EntrypointXmlWritesTableLinkExtractor extractor =
            new EntrypointXmlWritesTableLinkExtractor(PERSIST_ENGINE, LINK_TYPE);

    private static Artifact serviceEntrypoint(String fileRel, String name, String engine,
            String declaredTarget) {
        String id = "entrypoint.profile.service:" + fileRel + "#" + name;
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("architecturalRole", "role.entry");
        if (engine != null) {
            fields.put("engine", engine);
        }
        if (declaredTarget != null) {
            fields.put("declaredTarget", declaredTarget);
        }
        Evidence ev = new Evidence("entrypoint-xml", fileRel, 4, 6, "", "matched service",
                Confidence.INFERRED);
        return new Artifact(id, "entrypoint.profile.service", "root", name, fileRel + "#" + name,
                "service " + name, "search " + name, fileRel + ":L4", fields, "entrypoint-xml", "gen-1",
                List.of(ev));
    }

    /** A db.table artifact under the structured id 256 mints (here for table FOO / entity Foo). */
    private static Artifact dbTable(String tableName) {
        String id = ArtifactIds.databaseTable(tableName);
        Evidence ev = new Evidence("ofbiz-entity", "entitydef/entitymodel.xml", 2, 4, "", "modeled entity",
                Confidence.INFERRED);
        return new Artifact(id, "db.table", "root", tableName, tableName, "table " + tableName,
                "search " + tableName, "entitydef/entitymodel.xml:L2", Map.of(), "ofbiz-entity", "gen-1",
                List.of(ev));
    }

    @Test
    void mintsExactlyOneWritesLinkToTheModeledTableNotCalls() {
        Artifact service = serviceEntrypoint("framework/services.xml", "createFoo", "entity-auto", "Foo");
        Artifact table = dbTable("FOO");

        List<Link> links = extractor.extract(List.of(service, table));

        String expectedTarget = ArtifactIds.databaseTable("FOO");
        assertThat(links).singleElement().satisfies(l -> {
            assertThat(l.type()).isEqualTo("writes");
            assertThat(l.type()).isNotEqualTo("calls");
            assertThat(l.sourceId()).isEqualTo(
                    "entrypoint.profile.service:framework/services.xml#createFoo");
            assertThat(l.targetId()).isEqualTo(expectedTarget);
            assertThat(l.targetId()).isEqualTo(
                    "db.table:catalog=@missing;schema=@missing;table=u:FOO");
            assertThat(l.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(l.producer()).isEqualTo("entrypoint-xml");
            // The reason names the ENTITY and does NOT embed any CRUD verb (FR-009 / RC-002).
            assertThat(l.reason()).isEqualTo("entity-auto write on Foo");
            assertThat(l.reason()).doesNotContain("create").doesNotContain("update")
                    .doesNotContain("delete");
            assertThat(l.evidence()).singleElement().satisfies(e -> {
                assertThat(e.producer()).isEqualTo("entrypoint-xml");
                // Evidence is attributed to the service element's path + range (approximate-marked).
                assertThat(e.sourcePath()).isEqualTo("framework/services.xml");
                assertThat(e.lineStart()).isEqualTo(4);
                assertThat(e.lineEnd()).isEqualTo(6);
                assertThat(e.confidence()).isEqualTo(Confidence.INFERRED);
                assertThat(e.reason()).isEqualTo("entity-auto write on Foo");
            });
        });
    }

    @Test
    void writesEvidenceIsApproximateWhenServiceHasNoEndLine() {
        // FR-009/FR-017: when the service evidence carries no end line, the writes link records lineStart and
        // leaves lineEnd=null (approximate) — never fabricated by repeating lineStart.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("engine", "entity-auto");
        fields.put("declaredTarget", "Foo");
        Evidence ev = new Evidence("entrypoint-xml", "services.xml", 7, null, "", "matched service",
                Confidence.INFERRED);
        Artifact service = new Artifact("entrypoint.profile.service:services.xml#createFoo",
                "entrypoint.profile.service", "root", "createFoo", "services.xml#createFoo", "svc", "search",
                "services.xml:L7", fields, "entrypoint-xml", "gen-1", List.of(ev));
        Artifact table = dbTable("FOO");

        List<Link> links = extractor.extract(List.of(service, table));

        assertThat(links).singleElement().satisfies(l ->
                assertThat(l.evidence()).singleElement().satisfies(e -> {
                    assertThat(e.lineStart()).isEqualTo(7);
                    assertThat(e.lineEnd()).isNull(); // approximate, NOT fabricated as lineStart.
                }));
    }

    @Test
    void unmodeledEntityMintsNoLinkNonDangling() {
        // The service's declaredTarget has no indexed db.table → no link (non-dangling guard, US2).
        Artifact service = serviceEntrypoint("services.xml", "createBar", "entity-auto", "Bar");
        Artifact otherTable = dbTable("FOO"); // a DIFFERENT table is indexed, but not BAR.

        assertThat(extractor.extract(List.of(service, otherTable))).isEmpty();
    }

    @Test
    void nonEntityAutoServiceMintsNoLink() {
        // A java-engine service (even with a declaredTarget) is NOT a persistence terminal → no writes link.
        Artifact service = serviceEntrypoint("services.xml", "createBar", "java", "com.x.BarService");
        Artifact table = dbTable("COM_X_BAR_SERVICE");

        assertThat(extractor.extract(List.of(service, table))).isEmpty();
    }

    @Test
    void serviceWithoutDeclaredTargetMintsNoLink() {
        // An entity-auto service with no declaredTarget (the 1 corpus case via <auto-attributes>) → no link.
        Artifact service = serviceEntrypoint("services.xml", "createFoo", "entity-auto", null);
        Artifact table = dbTable("FOO");

        assertThat(extractor.extract(List.of(service, table))).isEmpty();
    }

    @Test
    void overrideMismatchDerivedIdDoesNotMatchIndexedTableSoNoLink() {
        // Authorized miss (Edge Cases / SC-002): the entity "FooBar" is indexed by 256 under an explicit
        // table-name override (FB_LEGACY), but 263 derives FOO_BAR from the name → the derived target dangles
        // → no link (not a wrong link to FB_LEGACY).
        Artifact service = serviceEntrypoint("services.xml", "createFooBar", "entity-auto", "FooBar");
        Artifact overrideTable = dbTable("FB_LEGACY"); // 256 indexed it under the override name.

        assertThat(extractor.extract(List.of(service, overrideTable))).isEmpty();
    }

    @Test
    void nonWritesLinkTypeMintsNoLinkDefensive() {
        // C11a defensive guard (FR-008): v1 is WRITES-ONLY. Even if the extractor were constructed with a
        // non-`writes` linkType (e.g. `calls` from a misconfigured profile that bypassed config validation),
        // it must mint ZERO links — never reverse-`calls` pollution from a service entrypoint.
        EntrypointXmlWritesTableLinkExtractor callsExtractor =
                new EntrypointXmlWritesTableLinkExtractor(PERSIST_ENGINE, "calls");
        Artifact service = serviceEntrypoint("framework/services.xml", "createFoo", "entity-auto", "Foo");
        Artifact table = dbTable("FOO");

        assertThat(callsExtractor.extract(List.of(service, table))).isEmpty();
    }

    @Test
    void manyEntityAutoServicesEachMintToTheirOwnTable() {
        // Multiple entity-auto services → one writes link each (no cross-talk), deterministic by source.
        Artifact createFoo = serviceEntrypoint("services.xml", "createFoo", "entity-auto", "Foo");
        Artifact updateFoo = serviceEntrypoint("services.xml", "updateFoo", "entity-auto", "Foo");
        Artifact createBar = serviceEntrypoint("services.xml", "createBar", "entity-auto", "Bar");
        Artifact fooTable = dbTable("FOO");
        Artifact barTable = dbTable("BAR");

        List<Link> links = extractor.extract(
                List.of(createFoo, updateFoo, createBar, fooTable, barTable));

        assertThat(links).hasSize(3);
        assertThat(links).extracting(Link::sourceId).containsExactlyInAnyOrder(
                createFoo.id(), updateFoo.id(), createBar.id());
        assertThat(links).filteredOn(l -> l.sourceId().equals(createBar.id()))
                .singleElement().satisfies(l ->
                        assertThat(l.targetId()).isEqualTo(ArtifactIds.databaseTable("BAR")));
    }
}
