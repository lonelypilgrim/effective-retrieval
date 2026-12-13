package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class PropertiesMigrationRiskLinkExtractor implements LinkExtractor {
    private static final String PRODUCER = "properties";
    private static final String GENERATION_ID = "graph-1";

    @Override
    public List<Link> extract(LinkContext context) {
        Set<String> sourceIds = new HashSet<>();
        List<Artifact> risks = new ArrayList<>();
        for (Artifact artifact : context.artifacts()) {
            if ("config.property".equals(artifact.kind())) {
                sourceIds.add(artifact.id());
            } else if (MigrationRiskFields.KIND.equals(artifact.kind())) {
                risks.add(artifact);
            }
        }
        if (sourceIds.isEmpty() || risks.isEmpty()) {
            return List.of();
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
                    PRODUCER, GENERATION_ID, List.of(evidence)));
        }
        return links;
    }
}
