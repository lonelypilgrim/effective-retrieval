package io.effective.retrieval.plugin.ofbiz;

import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginIntegrationRule;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;

/**
 * Feature 256 — the OFBiz Entity Engine persistence-sink plugin (plan §7). Produces {@code db.table}
 * (EXISTING kind, new producer {@code ofbiz-entity}, EXACT) and {@code reads}/{@code writes}
 * (EXISTING link types, new producer, HEURISTIC) from OFBiz {@code entitymodel*.xml} +
 * delegator/EntityQuery call sites.
 */
public class OfbizRetrievalPlugin implements RetrievalPlugin {

    /** The single pinned diagnostic sample limit for all four fan-out codes (project convention = 10). */
    public static final int DIAGNOSTIC_SAMPLE_LIMIT = 10;

    static final String PRODUCER = "ofbiz-entity";

    static final String DIAG_REDUCED_PRECISION = "ofbiz.entity.reduced_precision";
    static final String DIAG_UNRESOLVED_ENTITY_NAME = "ofbiz.entity.unresolved_entity_name";
    static final String DIAG_ENTITY_NOT_MODELED = "ofbiz.entity.entity_not_modeled";
    static final String DIAG_VIEW_ENTITY_SKIPPED = "ofbiz.entity.view_entity_skipped";
    static final String DIAG_ENTITY_NAME_CONFLICT = "ofbiz.entity.entity_name_conflict";
    static final String DIAG_XML_PARSE_FAILURE = "ofbiz.entity.xml_parse_failure";

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            "ofbiz-entity",
            "0.1.1",
            List.of(),
            List.of(),
            List.of("db.table"),
            List.of("reads", "writes"),
            List.of(DIAG_REDUCED_PRECISION, DIAG_UNRESOLVED_ENTITY_NAME, DIAG_ENTITY_NOT_MODELED,
                    DIAG_VIEW_ENTITY_SKIPPED, DIAG_ENTITY_NAME_CONFLICT, DIAG_XML_PARSE_FAILURE),
            List.of(
                    new PluginIntegrationRule("ofbiz-entity-method-reads-table", "java.method", "db.table",
                            "reads", LinkExtractionScope.PROJECT_WIDE, ""),
                    new PluginIntegrationRule("ofbiz-entity-method-writes-table", "java.method", "db.table",
                            "writes", LinkExtractionScope.PROJECT_WIDE, "")),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(new PluginConfigKey("filePatterns", "list<string>",
                    List.of("entitymodel*.xml"),
                    "File name glob patterns for OFBiz entitymodel XML files. The <entitymodel> root "
                            + "element sniff still gates extraction (FR-011). Default: [entitymodel*.xml]. "
                            + "CASE-INSENSITIVE.")));

    private final OfbizEntityModelExtractor artifactExtractor = new OfbizEntityModelExtractor();
    private final OfbizDelegatorLinkExtractor linkExtractor = new OfbizDelegatorLinkExtractor();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of(artifactExtractor);
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(linkExtractor);
    }
}
