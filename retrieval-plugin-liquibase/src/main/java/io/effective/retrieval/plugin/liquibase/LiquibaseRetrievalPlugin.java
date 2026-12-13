package io.effective.retrieval.plugin.liquibase;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDependency;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.sdk.PluginRootResolver;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 106 (roadmap B3): parses Liquibase XML changelogs read-only/offline (Option A — the Liquibase
 * library with {@code SECURE_PARSING=true}, no {@code Database}/JDBC) and materializes a {@code db.table}
 * artifact per {@code <createTable>} (converging with SQL/JPA/HBM tables of the same identity via the
 * coordinator's exact-id dedup — feature 102), a {@code liquibase.changeset} provenance artifact per
 * {@code <changeSet>}, and a {@code changeset.creates_table} link per createTable. Delivers the enterprise
 * chain entity → table → changeset.
 *
 * <p>All Liquibase knowledge is isolated in this ServiceLoader plugin JAR; core/runtime gain no Liquibase
 * dependency (constitution plugin-first boundary).
 */
public class LiquibaseRetrievalPlugin implements RetrievalPlugin {

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            "liquibase",
            "0.1.0",
            List.of(),
            // Optional integration: the sql-schema / jpa-hibernate plugins share the db.table identity, but
            // this plugin produces useful artifacts when they are absent.
            List.of(
                    new PluginDependency("PLUGIN", "sql-schema", "[0.1.0,1.0.0)", true,
                            "Converge Liquibase tables with SQL CREATE TABLE of the same identity"),
                    new PluginDependency("PLUGIN", "jpa-hibernate", "[0.1.0,1.0.0)", true,
                            "Converge Liquibase tables with JPA/HBM @Table of the same identity")),
            List.of("db.table", LiquibaseChangesetArtifactFactory.KIND),
            List.of(LiquibaseChangesetArtifactFactory.LINK_CREATES_TABLE),
            List.of(LiquibaseDiagnosticCodes.PARSE_FAILURE, LiquibaseDiagnosticCodes.BLANK_TABLE_NAME,
                    LiquibaseDiagnosticCodes.MALFORMED_SETTINGS,
                    // Feature 099: shared PluginRootResolver / path-aware acceptance codes.
                    "liquibase.no_roots_match",
                    "liquibase.unsafe_path",
                    "liquibase.defaults_displaced",
                    // Feature 100 FR-013: unknown-key diagnostic.
                    "liquibase.unknown_setting"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            // Feature 100 FR-007: self-describing config schema.
            List.of(
                    new PluginConfigKey("filePatterns", "list<string>",
                            List.of("*.xml"),
                            "File name glob patterns for Liquibase entry-point changelog discovery. " +
                            "Governs ENTRY-POINT discovery only (I-6); included changeSets are " +
                            "still gated by the content sniff. Default: [*.xml]."),
                    new PluginConfigKey("changelogs", "list<string>",
                            null,
                            "Explicit project-root-relative paths to entry-point changelog files. " +
                            "When set, replaces auto-discovery. Empty = auto-discover."),
                    new PluginConfigKey("searchPath", "list<string>",
                            null,
                            "Project-root-relative resource-root paths for resolving <include> paths " +
                            "that are resource-root-relative (e.g. api/src/main/resources).")));

    private final LiquibaseArtifactExtractor extractor = new LiquibaseArtifactExtractor();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public String summarize(Artifact artifact) {
        if (LiquibaseChangesetArtifactFactory.KIND.equals(artifact.kind())) {
            Object count = artifact.fields().get("createsTableCount");
            StringBuilder summary = new StringBuilder("Liquibase changeSet ").append(artifact.name());
            if (count instanceof Number n && n.intValue() > 0) {
                summary.append(" (creates ").append(n).append(" table(s))");
            }
            summary.append(" — ").append(artifact.sourceLocation());
            return summary.toString();
        }
        return artifact.summary();
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> {
            Map<String, Object> pluginSettings = context.projectProfile() == null
                    ? Map.of()
                    : context.projectProfile().pluginSettings();
            LiquibaseConfig config = LiquibaseConfig.fromSettings(pluginSettings);
            List<Diagnostic> rootDiagnostics = new ArrayList<>();
            List<Path> discoveryRoots = config.hasExplicitChangelogs()
                    ? List.of(projectRoot)
                    : PluginRootResolver.resolve(context.projectProfile(), "liquibase", projectRoot, List.of("."),
                            rootDiagnostics::add,
                            ProjectProfileRootKinds.RESOURCE_MAIN,
                            ProjectProfileRootKinds.RESOURCE_TEST,
                            ProjectProfileRootKinds.SQL_SOURCE);
            // Entry points are real files (path-aware, symlink-safe accept); parsed changeSet paths are
            // library-resolved and may be resource-root-relative, so they get the selector-only check.
            LiquibaseArtifactExtractor.Result result =
                    extractor.extract(projectRoot, config,
                            context.pathAwareAcceptor(projectRoot),
                            context::accepts,
                            discoveryRoots);
            rootDiagnostics.forEach(context::emit);
            result.diagnostics().forEach(context::emit);
            return result.artifacts();
        });
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(context -> {
            List<Link> links = new ArrayList<>();
            for (Artifact artifact : context.artifacts()) {
                if (LiquibaseChangesetArtifactFactory.KIND.equals(artifact.kind())) {
                    links.addAll(LiquibaseChangesetArtifactFactory.createsTableLinks(artifact));
                }
            }
            return links;
        });
    }
}
