package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 102: materializes a {@code db.table} artifact from JPA/Hibernate object-relational mapping
 * evidence, reusing the {@link DatabaseTableIdentity} already computed for the entity's {@code maps_to}
 * link target. The artifact id is byte-identical to the one a SQL {@code CREATE TABLE} of the same
 * normalized identity produces, so same-identity SQL + mapping tables converge through the indexing
 * coordinator's exact-id dedup (one artifact, merged evidence).
 *
 * <p>The additive {@code tableProvenance="mapping"} field marks the source as a hint; on a cross-source
 * merge the evidence list remains authoritative (a table is DDL-backed iff its merged evidence carries
 * a {@code sql-schema} entry). Module is fixed to {@code root} to match the SQL producer so a merged
 * artifact is consistent regardless of producer order.
 */
final class JpaTableArtifactFactory {
    static final String PRODUCER = JpaEvidenceFactory.PRODUCER;
    static final String PROVENANCE_FIELD = "tableProvenance";
    static final String PROVENANCE_MAPPING = "mapping";
    private static final String EVIDENCE_REASON = "Materialized db.table from object/relational mapping";

    private JpaTableArtifactFactory() {
    }

    /**
     * Feature 102: derive a {@code db.table} from an already-built {@code jpa.entity} artifact, reusing
     * the table identity it carries (no re-parse). Returns {@code null} when the entity has no table
     * mapping. Confidence comes from the entity's {@code tableConfidence} field (JPA annotation path:
     * EXACT/INFERRED); when absent (HBM explicit {@code table=}) it defaults to EXACT.
     */
    static Artifact tableArtifactFromEntity(Artifact entity) {
        Object tableId = entity.fields().get("tableId");
        if (tableId == null || String.valueOf(tableId).isBlank()) {
            return null;
        }
        String qualifierSource = String.valueOf(entity.fields().getOrDefault("qualifierSource", "missing"));
        DatabaseTableIdentity identity = DatabaseTableIdentity.parse(String.valueOf(tableId), qualifierSource);
        Confidence confidence = confidenceFrom(entity.fields().get("tableConfidence"));
        Evidence base = entity.evidence().isEmpty() ? null : entity.evidence().get(0);
        Integer lineStart = base == null ? null : base.lineStart();
        Integer lineEnd = base == null ? null : base.lineEnd();
        // The encoded id keeps only the normalized (case-folded) form for unquoted names; the entity's
        // "table" field preserves the original-case name, so prefer it for the display name.
        Object originalTable = entity.fields().get("table");
        String displayName = originalTable == null || String.valueOf(originalTable).isBlank()
                ? identity.table().original() : String.valueOf(originalTable);
        // Feature 338: the table artifact borrows the ENTITY's parser range. Whether that range exists
        // is a fact about the source entity, not about the pair we are about to write: an entity with no
        // evidence at all yields nothing to copy, and the resulting artifact carries no located line.
        // Branch on that provenance and let each path state its own literal precision — the emitted
        // lineStart/lineEnd are passed through unchanged either way, so no served span moves.
        boolean entityYieldedRange = base != null && base.lineStart() != null && base.lineEnd() != null;
        if (entityYieldedRange) {
            return tableArtifact(identity, confidence, displayName, entity.sourceLocation(), lineStart,
                    lineEnd, entity.generationId());
        }
        return unlocatedTableArtifact(identity, confidence, displayName, entity.sourceLocation(), lineStart,
                lineEnd, entity.generationId());
    }

    private static Confidence confidenceFrom(Object value) {
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Confidence.valueOf(text);
            } catch (IllegalArgumentException ignored) {
                // Fall through to the EXACT default for an unrecognized stored value.
            }
        }
        return Confidence.EXACT;
    }

    static Artifact tableArtifact(DatabaseTableIdentity identity, Confidence confidence, String sourcePath,
            Integer lineStart, Integer lineEnd, String generationId) {
        return tableArtifact(identity, confidence, identity.table().original(), sourcePath, lineStart, lineEnd,
                generationId);
    }

    /**
     * The located path: the caller copied a real parser range (both endpoints) from the source that
     * carries the mapping, so the emitted pair bounds the mapping declaration exactly.
     */
    static Artifact tableArtifact(DatabaseTableIdentity identity, Confidence confidence, String name,
            String sourcePath, Integer lineStart, Integer lineEnd, String generationId) {
        Evidence evidence = new Evidence(PRODUCER, sourcePath, lineStart, lineEnd, name,
                EVIDENCE_REASON, confidence, EvidencePrecision.EXACT_RANGE);
        return assemble(identity, name, sourcePath, generationId, evidence);
    }

    /**
     * Feature 338: the unlocated path — the source entity carried no parser range to copy, so the
     * emitted pair (whatever the entity had, typically both null) localises nothing within the file.
     * The only honest claim left is that the mapping lives in this file.
     */
    private static Artifact unlocatedTableArtifact(DatabaseTableIdentity identity, Confidence confidence,
            String name, String sourcePath, Integer lineStart, Integer lineEnd, String generationId) {
        Evidence evidence = new Evidence(PRODUCER, sourcePath, lineStart, lineEnd, name,
                EVIDENCE_REASON, confidence, EvidencePrecision.FILE_LEVEL);
        return assemble(identity, name, sourcePath, generationId, evidence);
    }

    private static Artifact assemble(DatabaseTableIdentity identity, String name, String sourcePath,
            String generationId, Evidence evidence) {
        String qualifiedName = identity.qualifiedName();
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put(PROVENANCE_FIELD, PROVENANCE_MAPPING);
        // Searchable text is the human-meaningful table/qualified name only. It MUST NOT include the
        // encoded id: that carries "@missing" sentinels which tokenize to "missing" and pollute search.
        return new Artifact(ArtifactIds.databaseTable(identity), "db.table", "root", name, qualifiedName,
                "Database table " + qualifiedName,
                name.equals(qualifiedName) ? name : name + " " + qualifiedName,
                sourcePath, Map.copyOf(fields), PRODUCER, generationId, List.of(evidence));
    }
}
