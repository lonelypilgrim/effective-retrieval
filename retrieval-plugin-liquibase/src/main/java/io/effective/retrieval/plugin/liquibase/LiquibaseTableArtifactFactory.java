package io.effective.retrieval.plugin.liquibase;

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
 * Feature 106: materializes a {@code db.table} artifact from a Liquibase {@code <createTable>}, reusing the
 * feature-102 {@link DatabaseTableIdentity} + {@link ArtifactIds#databaseTable(DatabaseTableIdentity)} so the
 * artifact id is byte-identical to the one a SQL {@code CREATE TABLE} or JPA {@code @Table} of the same
 * normalized identity produces. Same-identity tables therefore converge through the indexing coordinator's
 * exact-id dedup (one artifact, merged evidence). Module is fixed to {@code root} to match the SQL/JPA
 * producers so a merged artifact is producer-order-independent. The additive {@code tableProvenance="liquibase"}
 * field is a hint alongside the SQL producer's {@code "ddl"} and jpa-hibernate's {@code "mapping"}.
 */
final class LiquibaseTableArtifactFactory {
    static final String PRODUCER = LiquibaseDiagnosticCodes.PRODUCER;
    static final String PROVENANCE_FIELD = "tableProvenance";
    static final String PROVENANCE_VALUE = "liquibase";
    static final String QUALIFIER_SOURCE = "liquibase.changelog";

    private LiquibaseTableArtifactFactory() {
    }

    /**
     * Build a {@code db.table} from a parsed createTable defined in {@code file} (project-root-relative).
     * Returns {@code null} for a blank/whitespace table name (caller emits
     * {@link LiquibaseDiagnosticCodes#BLANK_TABLE_NAME} and mints nothing).
     */
    static Artifact tableArtifact(ParsedChangelog.ParsedCreateTable createTable, String file,
            String generationId) {
        String tableName = createTable.tableName();
        if (tableName == null || tableName.isBlank()) {
            return null;
        }
        DatabaseTableIdentity identity = identityOf(createTable);
        String qualifiedName = identity.qualifiedName();
        String displayName = identity.table().original();
        Evidence evidence = new Evidence(PRODUCER, file, createTable.line(), createTable.line(),
                "createTable " + tableName, "Liquibase createTable", Confidence.EXACT,
                EvidencePrecision.EXACT_LINE);
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put(PROVENANCE_FIELD, PROVENANCE_VALUE);
        fields.put("columnCount", createTable.columnCount());
        // Searchable text is the human table/qualified name only; never the encoded id (which carries
        // "@missing" sentinels that tokenize to "missing" and pollute search).
        String searchable = displayName.equals(qualifiedName) ? displayName : displayName + " " + qualifiedName;
        return new Artifact(ArtifactIds.databaseTable(identity), "db.table", "root", displayName, qualifiedName,
                "Database table " + qualifiedName, searchable, file, Map.copyOf(fields), PRODUCER, generationId,
                List.of(evidence));
    }

    static DatabaseTableIdentity identityOf(ParsedChangelog.ParsedCreateTable createTable) {
        boolean hasSchema = createTable.schemaName() != null && !createTable.schemaName().isBlank();
        boolean hasCatalog = createTable.catalogName() != null && !createTable.catalogName().isBlank();
        if (hasSchema || hasCatalog) {
            return DatabaseTableIdentity.qualified(createTable.catalogName(), createTable.schemaName(),
                    createTable.tableName(), QUALIFIER_SOURCE);
        }
        return DatabaseTableIdentity.unqualified(createTable.tableName(), QUALIFIER_SOURCE);
    }
}
