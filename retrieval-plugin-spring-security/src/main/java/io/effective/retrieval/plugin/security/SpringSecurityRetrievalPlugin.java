package io.effective.retrieval.plugin.security;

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

public class SpringSecurityRetrievalPlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "spring-security";
    static final String RULE_KIND = "security.rule";
    static final String LINK_SECURITY_PROTECTS = "security.protects";
    private static final String GRAPH_GENERATION_ID = "graph-1";

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            PLUGIN_ID, "0.1.1",
            List.of(), List.of(),
            List.of(RULE_KIND, MigrationRiskFields.KIND),
            List.of(LINK_SECURITY_PROTECTS, MigrationRiskFields.HAS_RISK),
            List.of(
                    "spring-security.no_roots_match",
                    "spring-security.malformed_settings",
                    "spring-security.unsafe_path",
                    "spring-security.defaults_displaced",
                    "spring-security.parse_failure",
                    "spring-security.misplaced_intercept_url",
                    "spring-security.file_too_large",
                    // Feature 100 FR-013: unknown-key diagnostic.
                    "spring-security.unknown_setting"),
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of("spring-security.rule-extractor",
                    // Feature 162 (FR-005/D4): PER_FILE_SAFE — the sole artifact extractor threads
                    // context.pathAwareAcceptor; rules + their migration-risk artifacts derive from each
                    // security XML file's own content (the rule→action join is a LINK extractor,
                    // re-link-all on the fast path).
                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
            // Feature 100 FR-007: self-describing config schema.
            List.of(
                    new PluginConfigKey("filePatterns", "list<string>",
                            List.of("applicationContext-security*.xml"),
                            "File name glob patterns for Spring Security XML configuration files. " +
                            "Replaces the default when set. CASE-INSENSITIVE.")));

    private final SpringSecurityRuleExtractor extractor = new SpringSecurityRuleExtractor();
    private final SpringProtectsLinkExtractor protectsLinkExtractor = new SpringProtectsLinkExtractor();
    private final SpringSecurityTypeRoleClassifier typeRoleClassifier = new SpringSecurityTypeRoleClassifier();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public String summarize(Artifact artifact) {
        if (!RULE_KIND.equals(artifact.kind())) return artifact.summary();
        Object pattern = artifact.fields().get("pattern");
        Object access = artifact.fields().get("access");
        Object method = artifact.fields().get("method");
        StringBuilder s = new StringBuilder("Security rule pattern=").append(pattern == null ? "?" : pattern);
        if (access != null) s.append(" access=").append(access);
        if (method != null) s.append(" method=").append(method);
        return s.toString();
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> {
            List<Artifact> artifacts = extractor.extract(
                    projectRoot, context.projectProfile(), context::emit,
                    context.pathAwareAcceptor(projectRoot));
            return withMigrationRisks(artifacts == null ? List.of() : artifacts);
        });
    }

    private static List<Artifact> withMigrationRisks(List<Artifact> rules) {
        if (rules.isEmpty()) {
            return List.of();
        }
        List<Artifact> artifacts = new ArrayList<>(rules.size() * 2);
        for (Artifact rule : rules) {
            artifacts.add(rule);
            artifacts.add(SpringSecurityRuleExtractor.securityRuleRisk(rule));
        }
        return artifacts;
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(context -> {
            List<Artifact> rules = new ArrayList<>();
            List<Artifact> actions = new ArrayList<>();
            List<Artifact> risks = new ArrayList<>();
            for (Artifact a : context.artifacts()) {
                switch (a.kind()) {
                    case RULE_KIND -> rules.add(a);
                    case "struts.action" -> actions.add(a);
                    case MigrationRiskFields.KIND -> risks.add(a);
                    default -> { /* ignore other kinds */ }
                }
            }
            List<Link> links = new ArrayList<>();
            links.addAll(protectsLinkExtractor.extract(rules, actions));
            links.addAll(migrationRiskLinks(rules, risks));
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

    @Override
    public List<RoleClassifier> roleClassifiers() {
        return List.of(typeRoleClassifier);
    }
}
