package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tiers for the sql-schema plugin's own link types.
 *
 * <p>Both {@code table.read_by} and {@code table.written_by} are {@link LinkTypeTier#DATA_ACCESS}: each
 * relates a database table to the code that touches it. The tier deliberately does NOT encode the READ
 * vs WRITE access mode — that is semantic-operation knowledge a strength tier cannot carry (FR-009).
 */
public class SqlSchemaLinkTypeContribution implements LinkTypeSemanticContribution {

    @Override
    public String pluginId() {
        return "sql-schema";
    }

    @Override
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                SqlSchemaRetrievalPlugin.LINK_TABLE_READ_BY, LinkTypeTier.DATA_ACCESS,
                SqlSchemaRetrievalPlugin.LINK_TABLE_WRITTEN_BY, LinkTypeTier.DATA_ACCESS,
                // Feature 509 (FR-010): a script relates to the tables it creates or changes.
                SqlSchemaRetrievalPlugin.LINK_SCRIPT_CREATES_TABLE, LinkTypeTier.DATA_ACCESS,
                SqlSchemaRetrievalPlugin.LINK_SCRIPT_REFERENCES_TABLE, LinkTypeTier.DATA_ACCESS);
    }

    @Override
    public Set<String> ownedArtifactKinds() {
        return Set.of("db.table", SqlScriptArtifactFactory.KIND);
    }
}
