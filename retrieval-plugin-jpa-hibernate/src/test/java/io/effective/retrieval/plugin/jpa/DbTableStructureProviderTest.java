package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Feature 109 (US1) — exact own-fields section content for {@link DbTableStructureProvider} over
 * CONSTRUCTED {@code db.table} artifacts. The provider is a pure function of the artifact's own
 * {@code name}/{@code qualifiedName}/{@code fields()} (no graph access): it MUST surface the
 * identity ({@code tableName}/{@code qualifiedName}), the qualified {@code schema}/{@code catalog}
 * ONLY when present, {@code tableProvenance} verbatim, {@code columnCount} only when numeric, and
 * it MUST NEVER leak the {@code @missing} sentinel from the encoded id.
 */
class DbTableStructureProviderTest {

    private static final String PROVIDER_KIND = "db.table";
    private final DbTableStructureProvider provider = new DbTableStructureProvider();

    @Test
    void declaresKindAndPluginId() {
        assertThat(provider.pluginId()).isEqualTo("jpa-hibernate");
        assertThat(provider.supportedKinds()).containsExactly(PROVIDER_KIND);
    }

    @Test
    void unqualifiedMappingTableOmitsSchemaCatalogColumnCountAndNeverLeaksMissingSentinel() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.unqualified("global_property", "missing");
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put("tableProvenance", "mapping");
        Artifact table = tableArtifact(identity, "global_property", fields);

        List<StructureSection> sections = provider.sections(table, new StructureContext(table, 50));

        assertThat(sections).extracting(StructureSection::name).containsExactly("identity");
        StructureSection identitySection = sections.get(0);
        assertThat(identitySection.items())
                .extracting(item -> item.label() + "=" + item.value())
                .containsExactly(
                        "tableName=global_property",
                        "qualifiedName=global_property",
                        "tableProvenance=mapping");
        // schema/catalog/columnCount absent for an unqualified JPA table.
        assertThat(identitySection.items()).extracting(StructureSectionItem::label)
                .doesNotContain("schema", "catalog", "columnCount");
        // The "@missing" sentinel lives only in the encoded id; it MUST NOT appear anywhere.
        assertThat(table.id()).contains("@missing");
        for (StructureSection section : sections) {
            for (StructureSectionItem item : section.items()) {
                assertThat(item.value()).doesNotContain("@missing");
                assertThat(item.label()).doesNotContain("@missing");
            }
        }
    }

    @Test
    void qualifiedTableSurfacesSchemaAndCatalogWithFaithfulValues() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified("app", "public", "global_property",
                "explicit");
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put("tableProvenance", "mapping");
        Artifact table = tableArtifact(identity, "global_property", fields);

        List<StructureSection> sections = provider.sections(table, new StructureContext(table, 50));

        assertThat(sections).extracting(StructureSection::name).containsExactly("identity");
        assertThat(sections.get(0).items())
                .extracting(item -> item.label() + "=" + item.value())
                .containsExactly(
                        "tableName=global_property",
                        "qualifiedName=app.public.global_property",
                        "schema=public",
                        "catalog=app",
                        "tableProvenance=mapping");
    }

    @Test
    void liquibaseTableSurfacesColumnCountAndProvenanceVerbatim() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.unqualified("global_property", "missing");
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put("tableProvenance", "liquibase");
        fields.put("columnCount", 7);
        Artifact table = tableArtifact(identity, "global_property", fields);

        List<StructureSection> sections = provider.sections(table, new StructureContext(table, 50));

        assertThat(sections.get(0).items())
                .extracting(item -> item.label() + "=" + item.value())
                .containsExactly(
                        "tableName=global_property",
                        "qualifiedName=global_property",
                        "tableProvenance=liquibase",
                        "columnCount=7");
    }

    @Test
    void ddlProvenanceRendersStoredStringVerbatim() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.unqualified("global_property", "missing");
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put("tableProvenance", "ddl");
        fields.put("columnCount", 3);
        Artifact table = tableArtifact(identity, "global_property", fields);

        List<StructureSection> sections = provider.sections(table, new StructureContext(table, 50));

        Map<String, String> items = labelToValue(sections.get(0));
        assertThat(items).containsEntry("tableProvenance", "ddl").containsEntry("columnCount", "3");
    }

    @Test
    void sectionsAreByteIdenticalAcrossRuns() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified("app", "public", "Person", "explicit");
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put("tableProvenance", "liquibase");
        fields.put("columnCount", 12);
        Artifact table = tableArtifact(identity, "Person", fields);

        List<StructureSection> first = provider.sections(table, new StructureContext(table, 50));
        List<StructureSection> second = provider.sections(table, new StructureContext(table, 50));

        assertThat(render(second)).isEqualTo(render(first));
    }

    @Test
    void honorsMaxItemsPerSectionCap() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified("app", "public", "Person", "explicit");
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put("tableProvenance", "liquibase");
        fields.put("columnCount", 12);
        Artifact table = tableArtifact(identity, "Person", fields);

        List<StructureSection> sections = provider.sections(table, new StructureContext(table, 2));

        assertThat(sections.get(0).items()).hasSize(2);
        assertThat(sections.get(0).items())
                .extracting(item -> item.label() + "=" + item.value())
                .containsExactly("tableName=Person", "qualifiedName=app.public.Person");
    }

    @Test
    void missingProvenanceAndOddColumnCountDegradeToOmittedItemsWithoutThrowing() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.unqualified("global_property", "missing");
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        // No tableProvenance; a non-numeric columnCount value.
        fields.put("columnCount", "not-a-number");
        Artifact table = tableArtifact(identity, "global_property", fields);

        List<StructureSection> sections = assertNoThrow(table);

        assertThat(sections.get(0).items())
                .extracting(item -> item.label() + "=" + item.value())
                .containsExactly("tableName=global_property", "qualifiedName=global_property");
        // Only the fixed allowlist of labels is surfaced — never an arbitrary fields() key.
        assertThat(sections.get(0).items()).extracting(StructureSectionItem::label)
                .containsExactlyInAnyOrder("tableName", "qualifiedName");
    }

    private List<StructureSection> assertNoThrow(Artifact table) {
        StructureContext ctx = new StructureContext(table, 50);
        assertThatCode(() -> provider.sections(table, ctx)).doesNotThrowAnyException();
        return provider.sections(table, ctx);
    }

    private static Map<String, String> labelToValue(StructureSection section) {
        Map<String, String> out = new LinkedHashMap<>();
        for (StructureSectionItem item : section.items()) {
            out.put(item.label(), item.value());
        }
        return out;
    }

    private static String render(List<StructureSection> sections) {
        StringBuilder sb = new StringBuilder();
        for (StructureSection section : sections) {
            sb.append(section.name()).append('|').append(section.title()).append('\n');
            for (StructureSectionItem item : section.items()) {
                sb.append("  ").append(item.label()).append('=').append(item.value())
                        .append('#').append(item.kind()).append('@').append(item.line()).append('\n');
            }
        }
        return sb.toString();
    }

    private static Artifact tableArtifact(DatabaseTableIdentity identity, String name, Map<String, Object> fields) {
        String qualifiedName = identity.qualifiedName();
        Evidence evidence = new Evidence("jpa-hibernate", "Person.java", 4, 4, name,
                "Materialized db.table", Confidence.EXACT);
        return new Artifact(identity.id(), "db.table", "root", name, qualifiedName,
                "Database table " + qualifiedName, name, "Person.java", Map.copyOf(fields),
                "jpa-hibernate", "gen-1", List.of(evidence));
    }
}
