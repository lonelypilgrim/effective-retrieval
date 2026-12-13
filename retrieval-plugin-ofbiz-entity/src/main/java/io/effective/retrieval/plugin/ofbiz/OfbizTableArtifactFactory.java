package io.effective.retrieval.plugin.ofbiz;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 256 — mints {@code db.table} artifacts from modeled {@code <entity>} declarations
 * (EXACT) and from unmodeled call-site salvage (HEURISTIC), deduping by id within a run and
 * strengthening to EXACT on a modeled/salvage convergence (FR-005a; plan §3).
 */
public final class OfbizTableArtifactFactory {

    static final String PRODUCER = "ofbiz-entity";
    static final String PROVENANCE_FIELD = "tableProvenance";
    static final String PROVENANCE_VALUE = "ofbiz.entitymodel";

    private OfbizTableArtifactFactory() {
    }

    /**
     * One mint request: a physical table name, its source location/line, the source entity-name,
     * and the confidence ({@code EXACT} modeled, {@code HEURISTIC} salvage).
     */
    public record TableMint(
            String physicalName,
            String entityName,
            String sourcePath,
            int line,
            Confidence confidence,
            String generationId) {
    }

    /** A per-id accumulator: the highest confidence wins; one evidence per distinct source location. */
    private static final class Accum {
        private final DatabaseTableIdentity identity;
        private final String entityName;
        private final String generationId;
        private Confidence confidence;
        // One evidence stub (sourcePath, line) per distinct declaration/call site, arrival order.
        private final List<TableMint> sites = new ArrayList<>();

        Accum(DatabaseTableIdentity identity, TableMint mint) {
            this.identity = identity;
            this.entityName = mint.entityName();
            this.generationId = mint.generationId();
            this.confidence = mint.confidence();
            this.sites.add(mint);
        }

        void add(TableMint mint) {
            if (mint.confidence().weight() > confidence.weight()) {
                confidence = mint.confidence();
            }
            this.sites.add(mint);
        }
    }

    /** Mint deduped {@code db.table} artifacts from the given requests (EXACT wins on convergence). */
    public static List<Artifact> tables(List<TableMint> mints) {
        Map<String, Accum> byId = new LinkedHashMap<>();
        for (TableMint mint : mints) {
            DatabaseTableIdentity identity = OfbizTableIdentity.identity(mint.physicalName());
            String id = io.effective.retrieval.core.api.model.ArtifactIds.databaseTable(identity);
            Accum accum = byId.get(id);
            if (accum == null) {
                byId.put(id, new Accum(identity, mint));
            } else {
                accum.add(mint);
            }
        }

        List<Artifact> tables = new ArrayList<>();
        for (Accum accum : byId.values()) {
            tables.add(toArtifact(accum));
        }
        return List.copyOf(tables);
    }

    private static Artifact toArtifact(Accum accum) {
        String id = io.effective.retrieval.core.api.model.ArtifactIds.databaseTable(accum.identity);
        String name = accum.identity.table().original();
        String qualifiedName = accum.identity.qualifiedName();
        Map<String, Object> fields = new LinkedHashMap<>(accum.identity.fields());
        fields.put(PROVENANCE_FIELD, PROVENANCE_VALUE);
        // One evidence per distinct source location, EACH carrying the strengthened node confidence
        // (FR-005a: EXACT wins when a modeled mint converges with a salvage mint within the run).
        List<Evidence> evidence = new ArrayList<>();
        for (TableMint site : accum.sites) {
            evidence.add(new Evidence(PRODUCER, site.sourcePath(), site.line(), site.line(),
                    name,
                    accum.confidence == Confidence.EXACT
                            ? "OFBiz entitymodel entity " + accum.entityName
                            : "OFBiz delegator-call salvage for entity " + accum.entityName,
                    accum.confidence, EvidencePrecision.PARTIAL_LINE));
        }
        String primarySourcePath = accum.sites.getFirst().sourcePath();
        return new Artifact(id, "db.table", "root", name, qualifiedName,
                "Database table " + qualifiedName,
                name.equals(qualifiedName) ? name : name + " " + qualifiedName,
                primarySourcePath, Map.copyOf(fields), PRODUCER, accum.generationId,
                List.copyOf(evidence));
    }
}
