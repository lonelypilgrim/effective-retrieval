package io.effective.retrieval.plugin.ofbiz;

import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 256 — the parsed OFBiz entity model returned by {@link OfbizEntityDiscovery#discover}
 * (plugin-internal; research D3). The SINGLE source of truth both phases read so the artifact
 * mint and the link edges can never diverge.
 *
 * @param files       the discovered entitymodel paths, project-root-relative, lexicographically sorted
 * @param entityMap   entity-name → table identity, override-aware, first-declaration-wins (FR-008a)
 * @param knownViews  every {@code <view-entity>} name (FR-004a)
 * @param entities    every physical {@code <entity>} declaration (for minting + evidence lines)
 * @param views       every {@code <view-entity>} declaration (for the view-skip diagnostic)
 * @param conflicts   the entity-name conflicts discovered while building {@code entityMap} (FR-005)
 * @param parseFailures the entitymodel files that failed XXE-safe parsing (FR-010)
 */
public record OfbizModel(
        List<String> files,
        Map<String, DatabaseTableIdentity> entityMap,
        Set<String> knownViews,
        List<OfbizEntityModel> entities,
        List<OfbizEntityModel> views,
        List<EntityNameConflict> conflicts,
        List<ParseFailure> parseFailures) {

    /** The activation gate: no entitymodel file discovered → the plugin is fully inert (FR-011). */
    public boolean isEmpty() {
        return files.isEmpty();
    }

    /** A divergent-table-name conflict for the same entity-name (FR-005/SC-016). */
    public record EntityNameConflict(
            String entityName,
            String winningTable,
            String winningPath,
            int winningLine,
            String losingTable,
            String losingPath,
            int losingLine) {
    }

    /** A per-file XXE-safe parse failure (FR-010). */
    public record ParseFailure(String sourcePath, String reason) {
    }
}
