package io.effective.retrieval.plugin.liquibase;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 106 (FR-012, RC-001): the plugin descriptor declares the new kind/link/diagnostics. */
class LiquibaseRetrievalPluginTest {

    private final LiquibaseRetrievalPlugin plugin = new LiquibaseRetrievalPlugin();

    @Test
    void descriptorDeclaresProducedKindsLinkTypesAndDiagnostics() {
        // ACTION
        PluginDescriptor descriptor = plugin.descriptor();

        // VERIFY
        assertThat(descriptor.id()).isEqualTo("liquibase");
        assertThat(descriptor.artifactKinds()).containsExactlyInAnyOrder("db.table", "liquibase.changeset");
        assertThat(descriptor.linkTypes()).containsExactly("changeset.creates_table");
        assertThat(descriptor.diagnostics())
                .containsExactlyInAnyOrder("liquibase.parse_failure", "liquibase.blank_table_name",
                        "liquibase.malformed_settings", "liquibase.no_roots_match",
                        "liquibase.unsafe_path", "liquibase.defaults_displaced",
                        // Feature 100 FR-013: unknown-key diagnostic.
                        "liquibase.unknown_setting");
        // Optional integration with sql-schema / jpa-hibernate (it converges on the shared db.table id).
        assertThat(descriptor.optional()).extracting(d -> d.id())
                .containsExactlyInAnyOrder("sql-schema", "jpa-hibernate");
    }

    @Test
    void summarizeDescribesAChangesetWithItsCreatedTableCount() {
        // SETUP: a changeset artifact creating one table.
        ParsedChangelog.ParsedChangeSet changeSet =
                new ParsedChangelog.ParsedChangeSet("bob", "42", "db/c.xml", 7, List.of());
        Artifact changeset = LiquibaseChangesetArtifactFactory.changesetArtifact(
                changeSet, List.of("db.table:x"), List.of(9), List.of("x"), "gen-1");

        // ACTION
        String summary = plugin.summarize(changeset);

        // VERIFY
        assertThat(summary).contains("Liquibase changeSet bob:42").contains("creates 1 table");
    }

    @Test
    void summarizeLeavesOtherKindsUnchanged() {
        // SETUP: a non-changeset artifact passes through.
        Artifact other = new Artifact("db.table:x", "db.table", "root", "x", "x", "Database table x", "x",
                "f.sql", Map.of(), "sql-schema", "gen-1", List.of(
                        new io.effective.retrieval.core.api.model.Evidence("sql-schema", "f.sql", 1, 1, "x",
                                "ddl", io.effective.retrieval.core.api.model.Confidence.EXACT)));

        // ACTION + VERIFY
        assertThat(plugin.summarize(other)).isEqualTo("Database table x");
    }

    @Test
    void sourceRootsConstrainDiscoveryWhenNoExplicitChangelogs(@TempDir Path root) throws Exception {
        // SETUP: sourceRoots narrows discovery to custom/resources. The old whole-tree fallback
        // would also parse db/default.xml, which must not happen when a relevant sourceRoot exists.
        write(root, "custom/resources/db/source.xml", changelog("""
                <changeSet id="1" author="source">
                  <createTable tableName="source_table"><column name="id" type="int"/></createTable>
                </changeSet>"""));
        write(root, "db/default.xml", changelog("""
                <changeSet id="1" author="default">
                  <createTable tableName="default_table"><column name="id" type="int"/></createTable>
                </changeSet>"""));
        ProjectProfile profile = new ProjectProfile("test", root, List.of(), List.of(),
                Map.of(), List.of(), Map.of(
                        ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("custom/resources")), "test");
        ExtractionContext context = new ExtractionContext(profile, query -> null);

        // ACTION
        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(root, context);

        // VERIFY: the narrowed discovery scope is also reported (the "." whole-tree default
        // is displaced by the configured sourceRoots), not silently applied.
        assertThat(artifacts).extracting(Artifact::sourceLocation)
                .containsOnly("custom/resources/db/source.xml");
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic ->
                assertThat(diagnostic.code()).isEqualTo("liquibase.defaults_displaced"));
    }

    @Test
    void pluginRootsOverrideScopesDiscoveryWithoutDisplacementNoise(@TempDir Path root) throws Exception {
        // SETUP: pluginSettings.liquibase.roots outranks both sourceRoots and the "." default.
        write(root, "plugin/changelogs/db/override.xml", changelog("""
                <changeSet id="1" author="override">
                  <createTable tableName="override_table"><column name="id" type="int"/></createTable>
                </changeSet>"""));
        write(root, "custom/resources/db/source.xml", changelog("""
                <changeSet id="1" author="source">
                  <createTable tableName="source_table"><column name="id" type="int"/></createTable>
                </changeSet>"""));
        ProjectProfile profile = new ProjectProfile("test", root, List.of(), List.of(),
                Map.of("liquibase", Map.of("roots", List.of("plugin/changelogs"))),
                List.of(), Map.of(
                        ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("custom/resources")), "test");
        ExtractionContext context = new ExtractionContext(profile, query -> null);

        // ACTION
        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(root, context);

        // VERIFY: only the override root is discovered; an explicit override is intent, not displacement.
        assertThat(artifacts).extracting(Artifact::sourceLocation)
                .containsOnly("plugin/changelogs/db/override.xml");
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void searchPathResolvedIncludesSurviveThePathAwareAcceptSplit(@TempDir Path root) throws Exception {
        // SETUP (regression, feature 108 interplay): the library reports included changeSets by their
        // RESOURCE-ROOT-relative path (org/acme/tables.xml), which does not exist under the project
        // root. The path-aware (filesystem-checked) accept must only gate entry points; changeSets get
        // the selector-only check, or every searchPath-resolved include silently disappears.
        write(root, "api/src/main/resources/master.xml",
                changelog("  <include file=\"org/acme/tables.xml\"/>"));
        write(root, "api/src/main/resources/org/acme/tables.xml", changelog("""
                <changeSet id="1" author="alice">
                  <createTable tableName="acme_table"><column name="id" type="int"/></createTable>
                </changeSet>"""));
        ProjectProfile profile = new ProjectProfile("test", root, List.of(), List.of(),
                Map.of("liquibase", Map.of(
                        "changelogs", List.of("api/src/main/resources/master.xml"),
                        "searchPath", List.of("api/src/main/resources"))),
                List.of(), Map.of(), "test");
        ExtractionContext context = new ExtractionContext(profile, query -> null);

        // ACTION
        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(root, context);

        // VERIFY: the included changeset and its table materialize despite the virtual changeSet path.
        assertThat(artifacts).filteredOn(a -> "liquibase.changeset".equals(a.kind()))
                .extracting(Artifact::id)
                .containsExactly("liquibase.changeset:alice:1:org/acme/tables.xml");
        assertThat(artifacts).filteredOn(a -> "db.table".equals(a.kind())).hasSize(1);
        assertThat(context.diagnostics()).isEmpty();
    }

    private static String changelog(String body) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <databaseChangeLog
                    xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd">
                """ + body + "\n</databaseChangeLog>\n";
    }

    private static void write(Path root, String relative, String content) throws Exception {
        Path target = root.resolve(relative);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content);
    }
}
