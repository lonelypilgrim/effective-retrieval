package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.sql.SqlTableReferenceExtractor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 288 — A1 per-reference {@code reads}/{@code writes} link emission, mirroring the sibling
 * feature 247 {@code MyBatisTableLinkExtractor}, but reading {@code config.property} artifacts off
 * {@link LinkContext#artifacts()} (the 287 {@code ResolvesConfigKeyLinkExtractor} cross-tier read
 * precedent — no plugin-to-plugin dependency). Builds links from the SHARED
 * {@link SqlTableReferenceExtractor}, so every link's target id is byte-identical to the {@code db.table}
 * node minted by {@link SqlConfigTableArtifactFactory} (INV-1). Emits its residue diagnostics directly
 * via {@code context.emit(...)} at THIS layer (not only computable from the shared util), so a future
 * wiring regression that stops calling the util correctly cannot silently drop the diagnostic.
 */
public final class SqlConfigTableLinkExtractor implements LinkExtractor {

    private static final String PRODUCER = "sqlconfig";
    private static final String GENERATION_ID = "graph-1";
    private static final String CONFIG_PROPERTY_KIND = "config.property";

    @Override
    public List<Link> extract(LinkContext context) {
        List<Artifact> properties = context.artifacts().stream()
                .filter(artifact -> CONFIG_PROPERTY_KIND.equals(artifact.kind()))
                .toList();

        List<Link> candidates = new ArrayList<>();
        for (Artifact property : properties) {
            Object rawValue = property.fields().get("value");
            if (!(rawValue instanceof String value)) {
                continue;
            }
            SqlTableReferenceExtractor.Result result = SqlTableReferenceExtractor.salvage(value);
            for (SqlTableReferenceExtractor.SalvagedRef ref : result.refs()) {
                candidates.add(link(property, ref));
            }
            for (SqlTableReferenceExtractor.Residue residue : result.residues()) {
                context.emit(diagnostic(property, residue));
            }
        }

        // FR-011: deterministic emission — sort by (sourceId, targetId), dedupe by the FULL triple
        // (sourceId, linkType, targetId) — two DISTINCT properties naming the same table yield TWO links.
        candidates.sort(Comparator.comparing(Link::sourceId).thenComparing(Link::targetId));
        List<Link> deduped = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Link link : candidates) {
            if (seen.add(link.sourceId() + "\u0000" + link.type() + "\u0000" + link.targetId())) {
                deduped.add(link);
            }
        }
        return deduped;
    }

    private Link link(Artifact property, SqlTableReferenceExtractor.SalvagedRef ref) {
        String targetId = ArtifactIds.databaseTable(ref.identity());
        String linkId = property.id() + ":" + ref.linkType() + ":" + targetId;
        String reason = "SQL " + ref.linkType() + " reference to " + ref.identity().qualifiedName()
                + " (" + ref.fragment() + ")" + confidenceSuffix(ref.confidence());
        Evidence evidence = new Evidence(PRODUCER, property.sourceLocation(), lineStart(property),
                lineEnd(property), ref.fragment(), reason, ref.confidence(),
                EvidencePrecision.EXACT_RANGE);
        return new Link(linkId, property.id(), targetId, ref.linkType(), ref.confidence(), reason,
                Map.of(), PRODUCER, property.generationId(), List.of(evidence));
    }

    /** FR-007/AC-007: a HEURISTIC (dynamic-shaped) reference's reason MUST explicitly note reduced
     * precision, not merely carry the HEURISTIC confidence band, so an agent reading the link's own
     * text (without cross-referencing the confidence enum) still sees the caveat. */
    private static String confidenceSuffix(Confidence confidence) {
        return confidence == Confidence.HEURISTIC ? " [reduced precision: dynamic-shaped SQL value]" : "";
    }

    private Diagnostic diagnostic(Artifact property, SqlTableReferenceExtractor.Residue residue) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("propertyId", property.id());
        details.put("token", residue.token());
        details.put("sourcePath", property.sourceLocation());
        details.put("lineStart", lineStart(property));
        details.put("lineEnd", lineEnd(property));
        details.put("targetEmitted", false);
        return new Diagnostic(residue.code(), DiagnosticSeverity.WARN,
                "Dynamic or unresolvable config-SQL table target could not be resolved: " + residue.token(),
                List.of(property.id()), property.sourceLocation(), property.evidence(),
                "Add a manual link or replace the placeholder with a literal table name", GENERATION_ID,
                PRODUCER, details);
    }

    private int lineStart(Artifact property) {
        return property.evidence().isEmpty() || property.evidence().getFirst().lineStart() == null
                ? 1
                : property.evidence().getFirst().lineStart();
    }

    private int lineEnd(Artifact property) {
        return property.evidence().isEmpty() || property.evidence().getFirst().lineEnd() == null
                ? lineStart(property)
                : property.evidence().getFirst().lineEnd();
    }
}
