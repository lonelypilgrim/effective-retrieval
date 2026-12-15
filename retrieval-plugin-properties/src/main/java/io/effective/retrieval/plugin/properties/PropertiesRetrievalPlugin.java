package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginIntegrationRule;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;

/**
 * Feature 067 — activates the properties plugin via the {@link RetrievalPlugin} SPI (ServiceLoader).
 * Descriptor declares ONLY what is produced: the {@code config.property} artifact kind, the
 * {@code configures} link type, and the {@code properties.malformed} diagnostic.
 */
public class PropertiesRetrievalPlugin implements RetrievalPlugin {

    private static final String PROPERTY_KIND = "config.property";

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            "properties",
            "0.2.0",
            List.of(),
            List.of(),
            // Feature 288: db.table is now ALSO produced by this plugin (the config-SQL persistence
            // sink, the 5th db.table producer after sql-schema/mybatis/ofbiz/jpa) so a config.property
            // whose value is a SQL statement gains a table node + reads/writes edges (FR-012).
            List.of(PROPERTY_KIND, MigrationRiskFields.KIND, "db.table"),
            List.of(PropertyConfiguresLinkExtractor.LINK_TYPE, MigrationRiskFields.HAS_RISK,
                    "reads", "writes"),
            List.of(PropertiesArtifactExtractor.MALFORMED_DIAGNOSTIC,
                    "properties.malformed_settings",
                    "properties.no_roots_match",
                    "properties.unsafe_path",
                    "properties.defaults_displaced",
                    SupplementalProperties.LIMITED, SupplementalProperties.FAILED,
                    // Feature 100 FR-013: unknown-key diagnostic.
                    "properties.unknown_setting",
                    // Feature 288: config-SQL table-reference diagnostics.
                    "sqlconfig.dynamic_sql_unresolved",
                    "sqlconfig.value_truncated"),
            // Ordered preference: a property links to a matching spring.bean first, else a java.class.
            List.of(new PluginIntegrationRule("property-to-bean", PROPERTY_KIND, "spring.bean",
                            PropertyConfiguresLinkExtractor.LINK_TYPE, LinkExtractionScope.PROJECT_WIDE, ""),
                    new PluginIntegrationRule("property-to-class", PROPERTY_KIND, "java.class",
                            PropertyConfiguresLinkExtractor.LINK_TYPE, LinkExtractionScope.PROJECT_WIDE, ""),
                    // Feature 288: TWO integration rules, one per direction, so neither is undocumented.
                    new PluginIntegrationRule("config-sql-to-table-reads", PROPERTY_KIND, "db.table",
                            "reads", LinkExtractionScope.PROJECT_WIDE, ""),
                    new PluginIntegrationRule("config-sql-to-table-writes", PROPERTY_KIND, "db.table",
                            "writes", LinkExtractionScope.PROJECT_WIDE, "")),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of("config.property-model",
                    // Feature 162 (FR-005/D4): PER_FILE_SAFE — the sole artifact extractor threads
                    // context.pathAwareAcceptor; each property + its migration-risk artifact derive from
                    // that one .properties file's own content.
                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
            // Feature 100 T037/FR-007: LOCKED *.properties default — no user override in v1 (C-1).
            List.of(
                    new PluginConfigKey("filePatterns", "list<string>",
                            "*.properties",
                            "File name glob pattern for Java .properties files. LOCKED to *.properties " +
                            "in v1 (not user-overridable). Declared for discoverability only."),
                    // Feature 282 (G1): case-insensitive regexes matched against a property KEY; a match
                    // indexes the value as [REDACTED]. Non-matching values are appended to searchableText
                    // (capped at 2000 chars). Overriding this list REPLACES the defaults.
                    new PluginConfigKey("redactKeyPatterns", "list<string>",
                            List.of("password", "passwd", "secret", "token", "api[._-]?key", "credential"),
                            "Case-insensitive regexes matched against a property KEY; a match indexes the "
                            + "value as [REDACTED]. Non-matching values are appended to searchableText "
                            + "(capped at 2000 chars). Overriding this list REPLACES the defaults.")),
            // Feature 178: edgeTypeDeclarations — empty (the accessor derives bare-name declarations).
            List.of(),
            // Feature 272 (T021/SC-003): the zero-core-change extensibility proof — config.property.key
            // becomes structurally searchable with NO edit to core/index/mcp/cli (EXACT confidence,
            // SINGLE/GLOB; the 'key' field exists on every config.property artifact).
            List.of(new StructuralAttribute(PROPERTY_KIND, "key", Cardinality.SINGLE, MatchStyle.GLOB,
                            Confidence.EXACT),
                    // Feature 282 (G1): the scrubbed (redacted-or-capped) value is exact-searchable too.
                    new StructuralAttribute(PROPERTY_KIND, "value", Cardinality.SINGLE, MatchStyle.GLOB,
                            Confidence.EXACT),
                    // Feature 290 (T011/FR-008): the deterministic provenance-classification "role"
                    // curated field (sql-statement | message-bundle | runtime-config) is exact-searchable,
                    // isolating configured-SQL properties from i18n message-bundle noise via
                    // structural_search(And(kind=config.property, role=sql-statement)) — NO core/index/
                    // MCP/CLI edit (rides the existing generic 272 attr.<key> path).
                    new StructuralAttribute(PROPERTY_KIND, "role", Cardinality.SINGLE, MatchStyle.GLOB,
                            Confidence.EXACT))
    );

    private final PropertiesArtifactExtractor artifactExtractor = new PropertiesArtifactExtractor();
    private final PropertyConfiguresLinkExtractor linkExtractor = new PropertyConfiguresLinkExtractor();
    private final PropertiesMigrationRiskLinkExtractor migrationRiskLinkExtractor =
            new PropertiesMigrationRiskLinkExtractor();
    private final SqlConfigTableLinkExtractor sqlConfigTableLinkExtractor = new SqlConfigTableLinkExtractor();

    @Override
    public String indexInputFingerprint(io.effective.retrieval.core.api.model.ProjectProfile profile) {
        return SupplementalProperties.fingerprint(profile);
    }

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) ->
                withMaterializedConfigTables(
                        artifactExtractor.extractWithMigrationRisks(projectRoot, context)));
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(linkExtractor, migrationRiskLinkExtractor, sqlConfigTableLinkExtractor);
    }

    /**
     * Feature 288 — append one {@code db.table} artifact per distinct table identity salvaged from the
     * just-built {@code config.property} artifacts' SQL-shaped values, via the SHARED
     * {@link SqlConfigTableArtifactFactory} (mirrors the sibling feature 247
     * {@code MyBatisRetrievalPlugin.withMaterializedTables}). The node id is byte-identical to the
     * {@link SqlConfigTableLinkExtractor}-emitted link target id (INV-1) because both call the same
     * shared salvage utility over the same scrubbed value.
     */
    private List<io.effective.retrieval.core.api.model.Artifact> withMaterializedConfigTables(
            List<io.effective.retrieval.core.api.model.Artifact> artifacts) {
        if (artifacts == null || artifacts.isEmpty()) {
            return artifacts == null ? List.of() : artifacts;
        }
        List<io.effective.retrieval.core.api.model.Artifact> properties = artifacts.stream()
                .filter(artifact -> PROPERTY_KIND.equals(artifact.kind()))
                .toList();
        List<io.effective.retrieval.core.api.model.Artifact> tables =
                SqlConfigTableArtifactFactory.tablesFromProperties(properties);
        if (tables.isEmpty()) {
            return artifacts;
        }
        List<io.effective.retrieval.core.api.model.Artifact> combined = new java.util.ArrayList<>(artifacts);
        combined.addAll(tables);
        return List.copyOf(combined);
    }
}
