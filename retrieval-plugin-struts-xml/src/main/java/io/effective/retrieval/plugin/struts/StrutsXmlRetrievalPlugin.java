package io.effective.retrieval.plugin.struts;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class StrutsXmlRetrievalPlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "struts-xml";
    static final String ACTION_KIND = "struts.action";
    /**
     * Feature 060 (C3) renamed {@code uses_bean} → {@code bean.backs_action}.
     * The previous emitter was silently broken on real corpora (field-key bug:
     * read {@code "class"} while the spring-beans plugin persists {@code "className"});
     * see {@link BeanBacksActionLinkExtractor}.
     */
    public static final String LINK_BEAN_BACKS_ACTION = BeanBacksActionLinkExtractor.LINK_TYPE;
    static final String LINK_RENDERS_TEMPLATE = "renders_template";
    private static final String GRAPH_GENERATION_ID = "graph-1";

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            PLUGIN_ID, "0.1.1",
            List.of(), List.of(),
            List.of(ACTION_KIND, MigrationRiskFields.KIND),
            List.of(LINK_BEAN_BACKS_ACTION, LINK_RENDERS_TEMPLATE, MigrationRiskFields.HAS_RISK),
            List.of(
                    "struts-xml.no_roots_match",
                    "struts-xml.malformed_settings",
                    "struts-xml.unsafe_path",
                    "struts-xml.defaults_displaced",
                    "struts-xml.parse_failure",
                    "struts-xml.misplaced_action",
                    BeanBacksActionLinkExtractor.DIAGNOSTIC_AMBIGUOUS,
                    BeanBacksActionLinkExtractor.DIAGNOSTIC_UNRESOLVED,
                    "struts-xml.file_too_large",
                    // Feature 100 O-4/FR-019: emitted by StrutsActionExtractor:174,364 but was undeclared.
                    "struts-xml.struts2_action_missing_required_attrs",
                    // Feature 100 FR-013: declared per-plugin unknown-key code.
                    "struts-xml.unknown_setting"),
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of("struts-xml.xml-extractor",
                    // Feature 162 (FR-005/D4): PER_FILE_SAFE — the sole artifact extractor threads
                    // context.pathAwareAcceptor; struts.action artifacts derive from each struts XML's
                    // own content (no cross-file <include> inlining at artifact extraction).
                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
            // Feature 100 FR-007: self-describing config schema — keys the plugin actually reads.
            List.of(
                    new PluginConfigKey("filePatterns", "list<string>",
                            List.of("struts.xml", "struts-*.xml"),
                            "File name glob patterns for Struts XML config files (e.g. struts.xml, " +
                            "struts-*.xml). Replaces the default when set. CASE-INSENSITIVE. " +
                            "Name-only matching (not path-matching)."),
                    new PluginConfigKey("resolveByActionPath", "boolean", true,
                            "Master gate for the action-path → Spring-bean resolution tier " +
                            "(feature 070/079). Default: true."),
                    new PluginConfigKey("actionPathPatterns", "list<string>",
                            List.of("/**"),
                            "Ant glob patterns scoping which action paths participate in the " +
                            "bean-resolution tier. Default: [/**] (all paths).")));

    private final StrutsActionExtractor actionExtractor = new StrutsActionExtractor();
    private final BeanBacksActionLinkExtractor beanBacksActionLinkExtractor = new BeanBacksActionLinkExtractor();
    private final StrutsTemplateLinkExtractor templateLinkExtractor = new StrutsTemplateLinkExtractor();
    private final StrutsActionRoleClassifier actionRoleClassifier = new StrutsActionRoleClassifier();

    @Override
    public List<RoleClassifier> roleClassifiers() {
        return List.of(actionRoleClassifier);
    }

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public String summarize(Artifact artifact) {
        // Feature 051 D5: deterministic summary built from fields.
        if (!ACTION_KIND.equals(artifact.kind())) return artifact.summary();
        Object path = artifact.fields().get("path");
        Object type = artifact.fields().get("type");
        Object method = artifact.fields().get("method");
        Object forwardsRaw = artifact.fields().get("forwards");
        int fwdCount = forwardsRaw instanceof java.util.List<?> l ? l.size() : 0;
        StringBuilder s = new StringBuilder("Struts action ");
        s.append(path == null ? "?" : path);
        if (type != null) s.append(" → ").append(type);
        if (method != null) s.append(" method=").append(method);
        s.append(" (").append(fwdCount).append(" forward").append(fwdCount == 1 ? "" : "s").append(")");
        return s.toString();
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> {
            List<Artifact> artifacts = actionExtractor.extract(
                    projectRoot, context.projectProfile(), context::emit,
                    context.pathAwareAcceptor(projectRoot));
            return withMigrationRisks(artifacts == null ? List.of() : artifacts);
        });
    }

    private static List<Artifact> withMigrationRisks(List<Artifact> actions) {
        if (actions.isEmpty()) {
            return List.of();
        }
        List<Artifact> artifacts = new ArrayList<>(actions.size() * 2);
        for (Artifact action : actions) {
            artifacts.add(action);
            artifacts.add(StrutsActionExtractor.legacyFrameworkRisk(action));
        }
        return artifacts;
    }

    /**
     * Feature 060 — sample limit for the INFO {@code bean.backs_action_unresolved}
     * diagnostic. Real-corpus indexes may have hundreds of POJO controllers with no
     * Spring bean backing; FR-010 mandates {@code DiagnosticBudget}-sampled output
     * to avoid flooding the diagnostics list. The convention (10) matches the
     * javascript plugin's {@code js.import_unresolved} budget.
     */
    private static final int BEAN_BACKS_ACTION_UNRESOLVED_SAMPLE_LIMIT = 10;

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(context -> {
            // Feature 060 / T046 fix: register the INFO diagnostic budget so
            // bean.backs_action_unresolved is sampled. WARN-tier diagnostics
            // (bean.backs_action_ambiguous) fall through emitBudgeted →
            // emit unbounded per ExtractionContext.emitBudgeted contract.
            context.budgetDiagnostics(BeanBacksActionLinkExtractor.DIAGNOSTIC_UNRESOLVED,
                    BEAN_BACKS_ACTION_UNRESOLVED_SAMPLE_LIMIT);
            List<Artifact> actions = new ArrayList<>();
            List<Artifact> beans = new ArrayList<>();
            List<Artifact> templates = new ArrayList<>();
            List<Artifact> risks = new ArrayList<>();
            for (Artifact a : context.artifacts()) {
                switch (a.kind()) {
                    case ACTION_KIND -> actions.add(a);
                    case "spring.bean" -> beans.add(a);
                    case "ftl.template" -> templates.add(a);
                    case MigrationRiskFields.KIND -> risks.add(a);
                    default -> { /* ignore other kinds */ }
                }
            }
            // Feature 070: resolve the OPT-IN action-path tier settings once per
            // extraction. Malformed settings emit struts-xml.malformed_settings (WARN,
            // already declared); WARN diagnostics are unbounded per emit contract.
            StrutsSettings strutsSettings = StrutsSettings.from(context.projectProfile(), context::emit);
            List<Link> links = new ArrayList<>();
            links.addAll(beanBacksActionLinkExtractor.extract(actions, beans, strutsSettings,
                    context::emitBudgeted));
            links.addAll(templateLinkExtractor.extract(actions, templates));
            links.addAll(migrationRiskLinks(actions, risks));
            return links;
        });
    }

    private static List<Link> migrationRiskLinks(List<Artifact> sources, List<Artifact> risks) {
        if (sources.isEmpty() || risks.isEmpty()) {
            return List.of();
        }
        Set<String> sourceIds = new HashSet<>();
        for (Artifact source : sources) {
            sourceIds.add(source.id());
        }
        List<Link> links = new ArrayList<>();
        for (Artifact risk : risks) {
            Object sourceIdValue = risk.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID);
            if (!(sourceIdValue instanceof String sourceId) || !sourceIds.contains(sourceId)) {
                continue;
            }
            Evidence evidence = risk.evidence().getFirst();
            Object category = risk.fields().get(MigrationRiskFields.CATEGORY);
            Object ruleKey = risk.fields().get(MigrationRiskFields.RULE_KEY);
            Map<String, Object> fields = new java.util.LinkedHashMap<>();
            if (category != null) fields.put(MigrationRiskFields.CATEGORY, category);
            if (ruleKey != null) fields.put(MigrationRiskFields.RULE_KEY, ruleKey);
            links.add(new Link(MigrationRiskFields.hasRiskLinkId(sourceId, risk.id()),
                    sourceId, risk.id(), MigrationRiskFields.HAS_RISK, Confidence.EXACT,
                    "Source artifact has migration risk " + risk.id(), fields,
                    PLUGIN_ID, GRAPH_GENERATION_ID, List.of(evidence)));
        }
        return links;
    }
}
