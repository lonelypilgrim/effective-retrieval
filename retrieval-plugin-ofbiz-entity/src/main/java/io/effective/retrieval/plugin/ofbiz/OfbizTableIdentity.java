package io.effective.retrieval.plugin.ofbiz;

import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import java.util.Map;

/**
 * Feature 256 — the SHARED OFBiz table-identity / salvage helper (the INV-1 keystone; data-model
 * §1/§3, plan §2). Pure functions consumed by BOTH {@link OfbizTableArtifactFactory} (node mint)
 * and {@link OfbizDelegatorLinkExtractor} (edge target) so a node id and an edge target id are
 * byte-identical by construction.
 */
public final class OfbizTableIdentity {

    /** The qualifier-source tag stamped into every {@link DatabaseTableIdentity} this plugin mints. */
    static final String QUALIFIER_SOURCE = "ofbiz.entitymodel";

    private OfbizTableIdentity() {
    }

    /**
     * The OFBiz {@code ModelUtil.javaNameToDbName} derivation: uppercase the first char, then insert
     * {@code _} before each subsequent uppercase char, all upper-cased
     * ({@code Party}→{@code PARTY}, {@code OrderHeader}→{@code ORDER_HEADER}).
     */
    public static String javaNameToDbName(String entityName) {
        if (entityName == null || entityName.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        // Upper-case the first char unconditionally (matches OFBiz ModelUtil).
        out.append(Character.toUpperCase(entityName.charAt(0)));
        for (int i = 1; i < entityName.length(); i++) {
            char c = entityName.charAt(i);
            if (Character.isUpperCase(c)) {
                out.append('_');
            }
            out.append(Character.toUpperCase(c));
        }
        return out.toString();
    }

    /** The physical table name: explicit {@code table-name} wins, else {@link #javaNameToDbName}. */
    public static String physicalTableName(OfbizEntityModel entity) {
        if (entity.tableName() != null && !entity.tableName().isBlank()) {
            return entity.tableName();
        }
        return javaNameToDbName(entity.entityName());
    }

    /** The {@link DatabaseTableIdentity} for an already-derived physical (UPPER) table name. */
    public static DatabaseTableIdentity identity(String physicalName) {
        return DatabaseTableIdentity.unqualified(physicalName, QUALIFIER_SOURCE);
    }

    /** The {@code db.table} artifact id for a physical name (via {@link ArtifactIds#databaseTable}). */
    public static String tableId(String physicalName) {
        return ArtifactIds.databaseTable(identity(physicalName));
    }

    /**
     * Resolve an edge target id for a delegator-call entity-name: consult {@code entityMap} FIRST
     * (override-aware), else derive directly (the unmodeled-salvage path). FR-008a.
     */
    public static DatabaseTableIdentity resolveEdgeTarget(String entityName,
            Map<String, DatabaseTableIdentity> entityMap) {
        DatabaseTableIdentity modeled = entityMap.get(entityName);
        if (modeled != null) {
            return modeled;
        }
        return identity(javaNameToDbName(entityName));
    }
}
