package io.effective.retrieval.tests.structure;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.Direction;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 109 (US1) — end-to-end proof over the REAL {@link ArtifactStructureService} +
 * {@code ServiceLoader} plugin set that registering {@link io.effective.retrieval.plugin.jpa.DbTableStructureProvider}
 * (1) suppresses the {@code artifact_structure.generic_fallback} for {@code db.table}, (2) yields
 * {@code responseConfidence == EXACT}, (3) emits the provider's typed identity section, and (4) the
 * cross-artifact context (the mapping entity + the creating changeset) appears in the CORE-composed
 * relationships block (the provider did NOT surface them) — the option-(a) fork resolution.
 */
class DbTableStructureEndToEndTest {

    private final ArtifactStructureService service =
            new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());

    @Test
    void dbTableGetsTypedIdentityNoFallbackExactConfidenceAndCoreSurfacedIncomingEdges() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.unqualified("global_property", "missing");
        String tableId = identity.id();
        Map<String, Object> tableFields = new LinkedHashMap<>(identity.fields());
        tableFields.put("tableProvenance", "mapping");
        Artifact table = new Artifact(tableId, "db.table", "root", "global_property",
                identity.qualifiedName(), "Database table global_property", "global_property",
                "GlobalProperty.java", Map.copyOf(tableFields), "jpa-hibernate", "gen-1",
                List.of(new Evidence("jpa-hibernate", "GlobalProperty.java", 8, 8, "global_property",
                        "Materialized db.table", Confidence.EXACT)));

        Artifact entity = new Artifact("jpa.entity:org.openmrs.GlobalProperty", "jpa.entity", "root",
                "GlobalProperty", "org.openmrs.GlobalProperty", "JPA entity", "GlobalProperty",
                "GlobalProperty.java", Map.of(), "jpa-hibernate", "gen-1",
                List.of(new Evidence("jpa-hibernate", "GlobalProperty.java", 3, 3, "GlobalProperty",
                        "entity", Confidence.EXACT)));

        Artifact changeset = new Artifact("liquibase.changeset:db/global_property.xml:create-gp",
                "liquibase.changeset", "root", "create-gp", "create-gp", "Liquibase changeset", "create-gp",
                "db/global_property.xml", Map.of(), "liquibase", "gen-1",
                List.of(new Evidence("liquibase", "db/global_property.xml", 5, 5, "create-gp",
                        "changeset", Confidence.EXACT)));

        Link mapsTo = new Link("maps_to:" + entity.id() + "->" + tableId, entity.id(), tableId, "maps_to",
                Confidence.EXACT, "entity maps to table", Map.of(), "jpa-hibernate", "gen-1",
                List.of(new Evidence("jpa-hibernate", "GlobalProperty.java", 3, 3, "@Table", "maps_to",
                        Confidence.EXACT)));
        Link createsTable = new Link("changeset.creates_table:" + changeset.id() + "->" + tableId,
                changeset.id(), tableId, "changeset.creates_table", Confidence.EXACT,
                "changeset creates table", Map.of(), "liquibase", "gen-1",
                List.of(new Evidence("liquibase", "db/global_property.xml", 5, 5, "createTable",
                        "creates_table", Confidence.EXACT)));

        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1",
                List.of(table, entity, changeset), List.of(mapsTo, createsTable));

        ArtifactStructure result = service.describe(snapshot, StructureRequest.of(tableId), List.of());

        // (i) provider owns the kind — no generic fallback.
        assertThat(codes(result)).doesNotContain("artifact_structure.generic_fallback");
        // (ii) EXACT confidence (complete sections, no truncation).
        assertThat(result.responseConfidence()).isEqualTo(Confidence.EXACT);
        // (iii) the provider's typed identity section.
        assertThat(result.sections()).extracting(StructureSection::name).containsExactly("identity");
        assertThat(result.sections().get(0).items())
                .extracting(item -> item.label() + "=" + item.value())
                .containsExactly("tableName=global_property", "qualifiedName=global_property",
                        "tableProvenance=mapping");
        // Sanity: the @missing sentinel from the encoded id never leaks into the section output.
        for (StructureSectionItem item : result.sections().get(0).items()) {
            assertThat(item.value()).doesNotContain("@missing");
        }

        // (iv) the relationships block: exactly two INCOMING edges, surfaced by core (not the provider).
        List<StructureRelationship> incoming = result.relationships().stream()
                .filter(r -> r.direction() == Direction.INCOMING)
                .toList();
        assertThat(incoming).hasSize(2);
        assertThat(result.relationships()).hasSize(2);
        StructureRelationship maps = byType(result, "maps_to");
        assertThat(maps.direction()).isEqualTo(Direction.INCOMING);
        assertThat(maps.neighborKind()).isEqualTo("jpa.entity");
        assertThat(maps.neighborName()).isEqualTo("GlobalProperty");
        StructureRelationship creates = byType(result, "changeset.creates_table");
        assertThat(creates.direction()).isEqualTo(Direction.INCOMING);
        assertThat(creates.neighborKind()).isEqualTo("liquibase.changeset");
        assertThat(creates.neighborName()).isEqualTo("create-gp");
    }

    @Test
    void redescribeYieldsByteIdenticalEnvelopeStructure() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified("app", "public", "Person", "explicit");
        Map<String, Object> tableFields = new LinkedHashMap<>(identity.fields());
        tableFields.put("tableProvenance", "liquibase");
        tableFields.put("columnCount", 5);
        Artifact table = new Artifact(identity.id(), "db.table", "root", "Person", identity.qualifiedName(),
                "Database table " + identity.qualifiedName(), "Person", "Person.java", Map.copyOf(tableFields),
                "liquibase", "gen-1",
                List.of(new Evidence("liquibase", "db/person.xml", 2, 2, "Person", "createTable",
                        Confidence.EXACT)));
        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1", List.of(table), List.of());

        ArtifactStructure first = service.describe(snapshot, StructureRequest.of(identity.id()), List.of());
        ArtifactStructure second = service.describe(snapshot, StructureRequest.of(identity.id()), List.of());

        assertThat(render(second)).isEqualTo(render(first));
        assertThat(render(first)).contains("tableName=Person", "schema=public", "catalog=app",
                "tableProvenance=liquibase", "columnCount=5");
    }

    private static StructureRelationship byType(ArtifactStructure result, String type) {
        return result.relationships().stream().filter(r -> type.equals(r.type())).findFirst().orElseThrow();
    }

    private static List<String> codes(ArtifactStructure result) {
        return result.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static String render(ArtifactStructure result) {
        StringBuilder sb = new StringBuilder();
        for (StructureSection section : result.sections()) {
            sb.append(section.name()).append('\n');
            for (StructureSectionItem item : section.items()) {
                sb.append("  ").append(item.label()).append('=').append(item.value())
                        .append('@').append(item.line()).append('\n');
            }
        }
        return sb.toString();
    }
}
