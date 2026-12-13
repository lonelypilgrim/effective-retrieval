package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.PluginDocumentation;
import io.effective.retrieval.core.api.model.PluginDocumentationSection;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class SqlSchemaRetrievalPlugin implements RetrievalPlugin {
    static final String LINK_TABLE_READ_BY = "table.read_by";
    static final String LINK_TABLE_WRITTEN_BY = "table.written_by";
    static final String LINK_SCRIPT_CREATES_TABLE = SqlScriptLinkFactory.CREATES_TABLE;
    static final String LINK_SCRIPT_REFERENCES_TABLE = SqlScriptLinkFactory.REFERENCES_TABLE;

    /**
     * Feature 377 / ROADMAP #262 — this plugin's OWN documentation, declared on its descriptor.
     *
     * <p>Feature 372 parked these bodies in {@code retrieval-mcp}'s
     * {@code mcp/plugin-docs/sections.json} with a named removal condition: "delete this file when
     * plugins declare their own {@link PluginDocumentation} in their descriptor". This is that
     * deletion. Bodies are byte-identical to the resource; nothing was authored, reworded or added.
     *
     * <p>{@code sourcePath} is deliberately EMPTY. The content is authored here, so there is no file
     * to cite, and an invented path would be exactly the fabricated metadata feature 372 removed from
     * {@code get_plugin_info}. Neither {@code title} nor {@code sourcePath} is served today.
     */
    private static final List<PluginDocumentation> DOCUMENTATION = List.of(
            new PluginDocumentation("sql-schema", List.of(
                    new PluginDocumentationSection("overview", "Overview", "",
                            "SQL schema retrieval model: canonical qualified db.table artifacts with line-aware DDL evidence, sql.parse_failure/sql.reduced_precision diagnostics, legacyId compatibility metadata, and access links. A SQL file with ALTER TABLE, CREATE INDEX or MERGE statements is also a sql.script artifact, linked by script.creates_table and script.references_table to the indexed tables it changes."),
                    new PluginDocumentationSection("route-to-table-sql", "Route to table (SQL)", "",
                            "SQL route-to-table playbook: use db.table:catalog=<component>;schema=<component>;table=<component>, preserve legacyId, report db.table.legacy_ambiguous for unsafe legacy lookups, and expose sql.parse_failure/sql.reduced_precision when SQL evidence cannot stay exact."))));

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            "sql-schema",
            // Feature 509 (FR-009): 0.2.0, so an index written by 0.1.0 re-extracts its SQL files.
            "0.2.0",
            List.of(),
            List.of(),
            List.of("db.table", SqlScriptArtifactFactory.KIND),
            // Feature 049 D12: split reverse-link into table.read_by + table.written_by
            // (preserves access-mode directionality, mirrors mybatis forward reads/writes).
            // Feature 178 (FR-016): the pre-049 "reads"/"writes" entries were a DEAD declaration — a
            // known registration mistake. sql-schema only ever emits table.read_by/table.written_by; the
            // forward "reads"/"writes" types are mybatis-owned single-owner types
            // (see MyBatisRetrievalPlugin.java). The dead declaration is now dropped so the per-plugin
            // emitted⊆declared gate holds and reads/writes are unambiguously mybatis-owned.
            // Feature 509 (FR-004): the script edges, script -> table.
            List.of(LINK_TABLE_READ_BY, LINK_TABLE_WRITTEN_BY, LINK_SCRIPT_CREATES_TABLE,
                    LINK_SCRIPT_REFERENCES_TABLE),
            List.of("sql.parse_failure", "sql.reduced_precision",
                    "sql-schema.no_roots_match", "sql-schema.malformed_settings"),
            List.of(),
            List.of(),
            DOCUMENTATION,
            List.of(),
            List.of(),
            List.of(),
            List.of("sql.schema-model",
                    // Feature 162 (FR-005/D4): PER_FILE_SAFE — the sole artifact extractor threads
                    // context::accepts; db.table artifacts derive from each SQL file's own DDL, and (509
                    // FR-008) a sql.script from its own file's statements alone.
                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
            // Feature 100 D-3: sql-schema configSchema deferred — declares nothing in v1.
            List.of()
    );

    private final SqlSchemaExtractor extractor = new SqlSchemaExtractor();
    private final SqlSchemaReverseLinkExtractor reverseLinkExtractor = new SqlSchemaReverseLinkExtractor();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public String summarize(Artifact artifact) {
        if (!"db.table".equals(artifact.kind())) return artifact.summary();
        Object cols = artifact.fields().get("columnCount");
        Object pk = artifact.fields().get("primaryKey");
        StringBuilder s = new StringBuilder("Database table ").append(artifact.name());
        if (cols instanceof Number n) s.append(" (").append(n).append(" columns)");
        if (pk != null) s.append(" PK=").append(pk);
        s.append(" — DDL at ").append(artifact.sourceLocation());
        return s.toString();
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> {
            Map<String, Object> pluginSettings = context.projectProfile() == null
                    ? Map.of()
                    : context.projectProfile().pluginSettings();
            SqlSchemaConfig config = SqlSchemaConfig.fromSettings(pluginSettings, projectRoot, context::emit);
            SqlSchemaExtractionResult result = extractor.extractWithDiagnostics(projectRoot, config,
                    context::accepts);
            result.diagnostics().forEach(context::emit);
            summarize(result.diagnostics()).forEach(context::summarize);
            return result.artifacts();
        });
    }

    /** Feature 509 (plan R6): the 0.1.0 {@code db.table:IF} id, withdrawn on upgrade. */
    @Override
    public Set<String> reboundArtifactIds(List<Artifact> artifacts, RebindingContext context) {
        return SqlScriptLegacyWithdrawals.verify(artifacts, context);
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(context -> {
            List<Artifact> tables = new ArrayList<>();
            List<Artifact> statements = new ArrayList<>();
            List<Artifact> scripts = new ArrayList<>();
            Set<String> tableIds = new HashSet<>();
            for (Artifact a : context.artifacts()) {
                switch (a.kind()) {
                    case "db.table" -> {
                        tables.add(a);
                        tableIds.add(a.id());
                    }
                    case "mybatis.statement" -> statements.add(a);
                    case SqlScriptArtifactFactory.KIND -> scripts.add(a);
                    default -> { /* ignore other kinds */ }
                }
            }
            List<Link> links = new ArrayList<>(reverseLinkExtractor.extract(tables, statements));
            links.addAll(SqlScriptLinkFactory.links(scripts, tableIds));
            return links;
        });
    }

    private List<DiagnosticSummary> summarize(List<Diagnostic> diagnostics) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        diagnostics.stream()
                .map(Diagnostic::code)
                .sorted()
                .forEach(code -> counts.merge(code, 1, Integer::sum));
        return counts.entrySet().stream()
                .map(entry -> new DiagnosticSummary(entry.getKey(), entry.getValue(), 0, entry.getValue()))
                .toList();
    }
}
