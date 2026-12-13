package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.sql.SqlTableReferenceExtractor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 288 — A2 node minting (mirror of the sibling feature 247 {@code MyBatisTableArtifactFactory}).
 * Mints one {@code db.table} artifact per distinct table identity salvaged from {@code config.property}
 * artifacts' stored {@code value} field, via the SHARED {@link SqlTableReferenceExtractor} (INV-1: both
 * this factory and {@link SqlConfigTableLinkExtractor} derive the identity from the same helper, so the
 * minted node id is byte-identical to every link's target id — no dangling drop).
 *
 * <p>The additive {@code tableProvenance="config.sql"} field is a self-describing HINT. Authority on a
 * cross-producer merge (this is the 5th {@code db.table} producer, after sql-schema/mybatis/ofbiz/jpa)
 * is determined by merged evidence (a table is DDL-backed iff its merged evidence carries a
 * {@code sql-schema} entry), NOT by this scalar field (the 247-established convention).
 */
final class SqlConfigTableArtifactFactory {

    static final String PRODUCER = "sqlconfig";
    static final String PROVENANCE_FIELD = "tableProvenance";
    static final String PROVENANCE_VALUE = "config.sql";
    private static final String CONFIG_PROPERTY_KIND = "config.property";

    private SqlConfigTableArtifactFactory() {
    }

    /** Accumulator: strongest confidence + first referencing property for one table identity. */
    private static final class Accum {
        private final DatabaseTableIdentity identity;
        private Confidence confidence;
        private final Artifact firstProperty;

        Accum(DatabaseTableIdentity identity, Confidence confidence, Artifact property) {
            this.identity = identity;
            this.confidence = confidence;
            this.firstProperty = property;
        }

        void strengthen(Confidence candidate) {
            if (candidate.weight() > confidence.weight()) {
                confidence = candidate;
            }
        }
    }

    /**
     * Feature 355 (FR-004): mints one {@code db.table} per <b>(referencing file, table identity)</b>,
     * not one per identity per pass — the shape {@code liquibase}, {@code mybatis},
     * {@code jpa-hibernate} and {@code ofbiz-entity} already use, with the coordinator's union dedup
     * merging same-id rows and unioning their evidence.
     *
     * <p><b>Why the pass-global accumulator had to go.</b> It elected the FIRST referencing property
     * and stamped the artifact with that file's location, so the artifact's provenance depended on
     * which other files happened to be in the pass. A full rebuild minted one {@code PATIENT} from
     * {@code a.properties}; an incremental pass with only {@code b.properties} changed minted it from
     * {@code b.properties} — same id, different source file, no change to {@code a}. And once the
     * reload was fixed (FR-002) the two would MERGE, giving the incremental run an evidence record the
     * full rebuild never had. Per file, both paths present the same multiset to dedup.
     *
     * <p>The artifact id stays the pure table identity, so the rows for one table across N files still
     * collide and merge. A file-qualified id would make both paths agree with each other and be wrong.
     */
    static List<Artifact> tablesFromProperties(List<Artifact> configProperties) {
        Map<String, Accum> byId = new LinkedHashMap<>();
        for (Artifact property : configProperties) {
            if (!CONFIG_PROPERTY_KIND.equals(property.kind())) {
                continue;
            }
            Object rawValue = property.fields().get("value");
            if (!(rawValue instanceof String value)) {
                continue;
            }
            SqlTableReferenceExtractor.Result result = SqlTableReferenceExtractor.salvage(value);
            for (SqlTableReferenceExtractor.SalvagedRef ref : result.refs()) {
                String id = ArtifactIds.databaseTable(ref.identity());
                // Feature 355: keyed per (file, identity). The MINTED id below is still the bare table
                // identity — this key only decides how many artifacts are minted, never what they are
                // called.
                String perFileKey = property.sourceLocation() + "\u0000" + id;
                Accum existing = byId.get(perFileKey);
                if (existing == null) {
                    byId.put(perFileKey, new Accum(ref.identity(), ref.confidence(), property));
                } else {
                    existing.strengthen(ref.confidence());
                }
            }
        }
        if (byId.isEmpty()) {
            return List.of();
        }
        List<Artifact> tables = new ArrayList<>(byId.size());
        for (Accum accum : byId.values()) {
            tables.add(tableArtifact(accum));
        }
        return List.copyOf(tables);
    }

    private static Artifact tableArtifact(Accum accum) {
        DatabaseTableIdentity identity = accum.identity;
        String id = ArtifactIds.databaseTable(identity);
        String name = identity.table().original();
        String qualifiedName = identity.qualifiedName();
        Artifact property = accum.firstProperty;
        Evidence base = property.evidence().isEmpty() ? null : property.evidence().getFirst();
        Integer lineStart = base == null ? null : base.lineStart();
        Integer lineEnd = base == null ? null : base.lineEnd();
        Evidence evidence = new Evidence(PRODUCER, property.sourceLocation(), lineStart, lineEnd, name,
                "Materialized db.table from config SQL statement", accum.confidence,
                EvidencePrecision.EXACT_RANGE);
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put(PROVENANCE_FIELD, PROVENANCE_VALUE);
        return new Artifact(id, "db.table", "root", name, qualifiedName,
                "Database table " + qualifiedName,
                name.equals(qualifiedName) ? name : name + " " + qualifiedName,
                property.sourceLocation(), Map.copyOf(fields), PRODUCER, property.generationId(),
                List.of(evidence));
    }
}
