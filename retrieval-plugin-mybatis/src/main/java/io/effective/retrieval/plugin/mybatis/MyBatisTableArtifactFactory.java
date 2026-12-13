package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 247 — A2 node minting (mirror of {@code JpaTableArtifactFactory}). Mints one
 * {@code db.table} artifact per distinct table identity salvaged from the {@code mybatis.statement}
 * artifacts' persisted {@code sql} field, via the SHARED {@link MyBatisTableSalvage} helper (H-2/D6).
 *
 * <p>Because both this factory and {@link MyBatisTableLinkExtractor} derive the identity from the
 * same helper and compute the id via {@link ArtifactIds#databaseTable(DatabaseTableIdentity)}, the
 * minted node id is byte-identical to every link's target id (INV-1) — no dangling drop.
 *
 * <p>The additive {@code tableProvenance="mybatis.sql"} field is a self-describing HINT. Authority on
 * a cross-producer merge is determined by merged evidence (a table is DDL-backed iff its merged
 * evidence carries a {@code sql-schema} entry), NOT by this scalar field (D3). Module is {@code root}
 * to match the SQL/JPA producers so a merged artifact is producer-order-consistent. No
 * {@code versionBand} is stamped, so the node never enters the band-conflict path (INV-3).
 */
final class MyBatisTableArtifactFactory {
    static final String PRODUCER = "mybatis";
    static final String PROVENANCE_FIELD = "tableProvenance";
    static final String PROVENANCE_VALUE = "mybatis.sql";

    private MyBatisTableArtifactFactory() {
    }

    static Artifact fromReference(DatabaseTableIdentity identity, List<Evidence> evidence) {
        String name = identity.table().original();
        String qualified = identity.qualifiedName();
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put(PROVENANCE_FIELD, PROVENANCE_VALUE);
        return new Artifact(identity.id(), "db.table", "root", name, qualified,
                "Database table " + qualified, qualified, evidence.getFirst().sourcePath(),
                Map.copyOf(fields), PRODUCER, MyBatisLineage.GENERATION, evidence);
    }

    /** Accumulator: strongest confidence + first referencing statement for one table identity. */
    private static final class Accum {
        private final DatabaseTableIdentity identity;
        private Confidence confidence;
        private final Artifact firstStatement;

        Accum(DatabaseTableIdentity identity, Confidence confidence, Artifact statement) {
            this.identity = identity;
            this.confidence = confidence;
            this.firstStatement = statement;
        }

        void strengthen(Confidence candidate) {
            if (candidate.weight() > confidence.weight()) {
                confidence = candidate;
            }
        }
    }

    static List<Artifact> tablesFromStatements(List<Artifact> statements) {
        Map<String, Accum> byId = new LinkedHashMap<>();
        for (Artifact statement : statements) {
            MyBatisTableSalvage.Result result = MyBatisTableSalvage.salvage(statement);
            for (MyBatisTableSalvage.SalvagedRef ref : result.refs()) {
                String id = ArtifactIds.databaseTable(ref.identity());
                Accum existing = byId.get(id);
                if (existing == null) {
                    byId.put(id, new Accum(ref.identity(), ref.confidence(), statement));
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
        Artifact statement = accum.firstStatement;
        Evidence base = statement.evidence().isEmpty() ? null : statement.evidence().getFirst();
        Integer lineStart = base == null ? null : base.lineStart();
        Integer lineEnd = base == null ? null : base.lineEnd();
        Evidence evidence = new Evidence(PRODUCER, statement.sourceLocation(), lineStart, lineEnd, name,
                "Materialized db.table from MyBatis SQL statement", accum.confidence,
                EvidencePrecision.EXACT_RANGE);
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put(PROVENANCE_FIELD, PROVENANCE_VALUE);
        return new Artifact(id, "db.table", "root", name, qualifiedName,
                "Database table " + qualifiedName,
                name.equals(qualifiedName) ? name : name + " " + qualifiedName,
                statement.sourceLocation(), Map.copyOf(fields), PRODUCER, statement.generationId(),
                List.of(evidence));
    }
}
