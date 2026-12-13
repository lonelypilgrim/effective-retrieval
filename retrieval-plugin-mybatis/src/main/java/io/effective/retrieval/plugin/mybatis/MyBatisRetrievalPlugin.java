package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.PluginDocumentation;
import io.effective.retrieval.core.api.model.PluginDocumentationSection;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDependency;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginIntegrationRule;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import java.util.List;
import java.util.Set;

public class MyBatisRetrievalPlugin implements RetrievalPlugin {
    private static final String STATEMENT_KIND = "mybatis.statement";
    // Feature 065: aggregate one-per-mapper-file artifact kind (additive, plugin-owned).
    private static final String MAPPER_KIND = "mybatis.mapper";
    /**
     * Feature 377 / ROADMAP #262 — this plugin's OWN documentation, declared on its descriptor.
     *
     * <p>Feature 372 parked these bodies in {@code retrieval-mcp}'s
     * {@code mcp/plugin-docs/sections.json} with a named removal condition: "delete this file when
     * plugins declare their own {@link PluginDocumentation} in their descriptor". This is that
     * deletion. Feature 405 updates this MyBatis playbook to describe the current analysis.
     *
     * <p>{@code sourcePath} is deliberately EMPTY. The content is authored here, so there is no file
     * to cite, and an invented path would be exactly the fabricated metadata feature 372 removed from
     * {@code get_plugin_info}. Neither {@code title} nor {@code sourcePath} is served today.
     */
    private static final List<PluginDocumentation> DOCUMENTATION = List.of(
            new PluginDocumentation("mybatis", List.of(
                    new PluginDocumentationSection("route-to-table-mybatis", "Route to table (MyBatis)", "",
                            "MyBatis route-to-table analysis supports XML and annotated mapper statements. JSqlParser supplies directional references from bounded SQL shapes, with heuristic fallback on verified SQL spans. Inspect coverage, conditions, and source evidence. Unresolved input can report mybatis.dynamic_sql_unresolved. Rejected mapper XML can report mybatis.xml_parse_failure."))));

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            "mybatis",
            "0.2.9",
            List.of(),
            List.of(new PluginDependency("PLUGIN", "spring-beans", "", true,
                    "Skip Spring mapper injection links")),
            // Feature 247: db.table is now produced by this plugin (the persistence sink) so that
            // MyBatis-only projects gain table nodes + reads/writes edges (FR-009).
            List.of(STATEMENT_KIND, MAPPER_KIND, "db.table"),
            // Feature 060 C4: class.implements_statement bridges java.class(DAO) → mybatis.statement,
            // closing the previously-missing spring.bean → mybatis.statement chain hop.
            List.of("reads", "writes", ClassImplementsStatementLinkExtractor.LINK_TYPE),
            List.of("mybatis.dynamic_sql_unresolved", "mybatis.xml_parse_failure",
                    "mybatis.sql_fallback", "mybatis.source_unresolved", "mybatis.sql_analysis_aborted",
                    ClassImplementsStatementLinkExtractor.DIAGNOSTIC_UNRESOLVED,
                    // Feature 100 FR-013: unknown-key diagnostic.
                    "mybatis.unknown_setting",
                    // Feature 100 FR-020: configured filePatterns matched zero files.
                    "mybatis.no_roots_match"),
            List.of(new PluginIntegrationRule("mybatis-statement-to-table", STATEMENT_KIND, "db.table", "reads",
                    LinkExtractionScope.PROJECT_WIDE, "")),
            List.of(),
            DOCUMENTATION,
            List.of(),
            List.of(),
            List.of(),
            List.of("mybatis.mapper-model",
                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PROJECT_INPUTS),
            // Feature 100 FR-007: self-describing config schema.
            List.of(
                    new PluginConfigKey("filePatterns", "list<string>",
                            List.of("*.xml"),
                            "File name glob patterns for MyBatis mapper XML files. " +
                            "The <mapper> root element / DOCTYPE sniff still gates artifact " +
                            "creation (FR-003). Default: [*.xml]. CASE-INSENSITIVE."),
                    new PluginConfigKey("databaseId", "string", null, "Known MyBatis database selector."),
                    new PluginConfigKey("identifierValues", "map<string,list<string>>", null,
                            "Finite nonsecret identifier values for symbolic SQL substitution."))
    );

    private final ClassImplementsStatementLinkExtractor classImplementsStatementLinkExtractor =
            new ClassImplementsStatementLinkExtractor();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> {
            MyBatisLineage.Run result = context.parseRunState().computeIfAbsentTransient(
                    MyBatisAnalysis.RUN_SLOT, () -> MyBatisLineage.analyze(projectRoot, context));
            context.budgetDiagnostics("mybatis.dynamic_sql_unresolved", MyBatisLineage.DIAGNOSTIC_LIMIT);
            context.budgetDiagnostics("mybatis.sql_fallback", MyBatisLineage.DIAGNOSTIC_LIMIT);
            result.diagnostics().forEach(context::emitBudgeted);
            return result.artifacts();
        });
    }

    /**
     * Feature 060 — sample limit for the INFO {@code mybatis.class_unresolved}
     * diagnostic. Real-corpus indexes may have many mappers whose namespace
     * does not correspond to an indexed java.class (DAO interfaces outside
     * the configured source roots); FR-010 mandates {@code DiagnosticBudget}-
     * sampled output. Convention 10 matches javascript plugin's sample limit.
     */
    private static final int CLASS_UNRESOLVED_SAMPLE_LIMIT = 10;

    @Override
    public Set<String> reboundArtifactIds(List<Artifact> artifacts, RebindingContext context) {
        return MyBatisWithdrawals.verify(artifacts, context);
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(
                context -> {
                    MyBatisLineage.Run result = context.parseRunState().get(MyBatisAnalysis.RUN_SLOT);
                    return result == null ? MyBatisTableLinkExtractor.projectAnalyzed(context.artifacts())
                            : result.directionalLinks();
                },
                // Feature 060 C4: class.implements_statement bridge. Register
                // the budget so mybatis.class_unresolved is sampled per FR-010.
                context -> {
                    context.budgetDiagnostics(ClassImplementsStatementLinkExtractor.DIAGNOSTIC_UNRESOLVED,
                            CLASS_UNRESOLVED_SAMPLE_LIMIT);
                    return classImplementsStatementLinkExtractor.extract(context, context::emitBudgeted);
                }
        );
    }

}
