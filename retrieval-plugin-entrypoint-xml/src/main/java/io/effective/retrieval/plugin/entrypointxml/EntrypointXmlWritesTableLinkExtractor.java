package io.effective.retrieval.plugin.entrypointxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 263 (D-1a-iii, FR-001/FR-002/FR-004a/FR-009, C11a) — the entity-auto persistence-terminal JOIN: a
 * LINK extractor over the full materialized artifact set (same pass model as 262's {@code invokes_service}
 * join → NO indexing-order dependency). For each {@code entrypoint.profile.service} artifact whose
 * {@code engine} equals the configured persistence {@code engine} (e.g. {@code entity-auto}) and which carries
 * a {@code declaredTarget} (the entity name, persisted by 262), it derives the structured {@code db.table} id
 * via {@code ArtifactIds.databaseTable(OfbizEntityTableNaming.deriveTableName(declaredTarget))} (256-matching)
 * and mints ONE {@code writes} link service→{@code db.table} — ONLY when that {@code db.table} is indexed
 * (non-dangling guard, FR-001).
 *
 * <p>NOT a {@code calls} edge (C11a/FR-008). The verb is NOT captured (entity-auto is 100% writes); the reason
 * is {@code "entity-auto write on <entity>"} (FR-009 — no CRUD verb embedded). Evidence is attributed to the
 * service element's path + range (approximate-marked from the service artifact's evidence), INFERRED. An
 * entity declared under an explicit {@code <entity table-name>} override yields a derived id that won't match
 * the indexed id → the non-dangling guard makes that an honest miss (no wrong link), parity-guarded by
 * {@code DbTableIdParityContractTest}.
 */
public final class EntrypointXmlWritesTableLinkExtractor {

    static final String PRODUCER = "entrypoint-xml";
    private static final String GENERATION_ID = "graph-1";
    /** Feature 263 (C11a/FR-008) — v1 is WRITES-ONLY: the only link type this extractor will ever mint. */
    static final String WRITES_LINK_TYPE = "writes";

    private final String engine;
    private final String linkType;

    /**
     * @param engine   the service-engine value that triggers the persistence terminal (e.g. {@code entity-auto})
     * @param linkType the (reused 256) link type to mint (e.g. {@code writes})
     */
    public EntrypointXmlWritesTableLinkExtractor(String engine, String linkType) {
        this.engine = engine;
        this.linkType = linkType;
    }

    public List<Link> extract(List<Artifact> artifacts) {
        if (engine == null || engine.isBlank() || linkType == null || linkType.isBlank()) {
            return List.of(); // no descriptor configured → no persistence-terminal links (byte-identical 262).
        }
        if (!WRITES_LINK_TYPE.equals(linkType)) {
            // C11a/FR-008 defensive guard: v1 is WRITES-ONLY. A non-`writes` linkType (e.g. a misconfigured
            // `calls` that bypassed config validation) must mint ZERO links — never reverse-`calls` pollution.
            return List.of();
        }
        // Index every present db.table id so the non-dangling guard is NOT indexing-order-dependent (FR-004a).
        Set<String> indexedTables = new LinkedHashSet<>();
        for (Artifact artifact : artifacts) {
            if ("db.table".equals(artifact.kind())) {
                indexedTables.add(artifact.id());
            }
        }
        List<Link> links = new ArrayList<>();
        for (Artifact service : artifacts) {
            if (!EntrypointXmlArtifactExtractor.SERVICE_KIND.equals(service.kind())) {
                continue;
            }
            if (!engine.equals(stringField(service, "engine"))) {
                continue; // not the configured persistence engine → no writes link.
            }
            String declaredTarget = stringField(service, "declaredTarget");
            if (declaredTarget == null || declaredTarget.isBlank()) {
                continue; // no entity name (e.g. the <auto-attributes> case) → honest miss, no link.
            }
            String tableName = OfbizEntityTableNaming.deriveTableName(declaredTarget);
            if (tableName.isEmpty()) {
                continue;
            }
            String tableId = ArtifactIds.databaseTable(tableName);
            if (!indexedTables.contains(tableId)) {
                continue; // non-dangling guard: the derived db.table is not indexed → no link (US2 / override).
            }
            links.add(link(service, tableId, declaredTarget));
        }
        return links;
    }

    private Link link(Artifact service, String tableId, String entityName) {
        Evidence source = service.evidence().isEmpty() ? null : service.evidence().get(0);
        String sourcePath = source != null && source.sourcePath() != null && !source.sourcePath().isBlank()
                ? source.sourcePath() : service.sourceLocation();
        Integer lineStart = source != null ? source.lineStart() : null;
        Integer lineEnd = source != null ? source.lineEnd() : null;
        // FR-009 / RC-002: the reason names the ENTITY; it does NOT embed the CRUD verb (entity-auto is 100%
        // writes — the verb never changes the link type).
        String reason = "entity-auto write on " + entityName;
        Evidence evidence = new Evidence(PRODUCER, sourcePath, lineStart, lineEnd, "", reason,
                Confidence.INFERRED, EvidencePrecision.EXACT_RANGE);
        String id = service.id() + ":" + linkType + ":" + tableId;
        return new Link(id, service.id(), tableId, linkType, Confidence.INFERRED, reason, Map.of(), PRODUCER,
                GENERATION_ID, List.of(evidence));
    }

    private static String stringField(Artifact artifact, String key) {
        Object value = artifact.fields().get(key);
        return value instanceof String s ? s : null;
    }
}
