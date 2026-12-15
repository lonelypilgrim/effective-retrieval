package io.effective.retrieval.core.api.output;

import io.effective.retrieval.core.api.model.DiffSummary;
import io.effective.retrieval.core.api.model.FileSeedCount;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.api.model.ImpactOrigins;
import io.effective.retrieval.core.api.model.SeedRange;
import io.effective.retrieval.core.api.model.UnmappedRegion;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 531 (FR-007, FR-015, FR-017): the one served projection of a multi-origin reply's {@code originCap},
 * {@code origins} and {@code diff} keys, in payload order. The MCP payload writes it and the response estimator
 * charges its serialized length, so the charge and the bytes cannot drift apart.
 */
public final class ImpactOriginsProjection {

    private ImpactOriginsProjection() {
    }

    /** {@code originCap}, {@code origins} and (when present) {@code diff}, each null-omitting. */
    public static Map<String, Object> fields(ImpactOrigins origins) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("originCap", origins.originCap());
        List<Map<String, Object>> entries = new ArrayList<>(origins.entries().size());
        for (ImpactOrigin origin : origins.entries()) {
            entries.add(origin(origin));
        }
        fields.put("origins", entries);
        if (origins.identity() != null) {
            fields.put("cursorFingerprint", origins.identity().fingerprint());
        }
        if (origins.diff() != null) {
            fields.put("diff", diff(origins.diff()));
        }
        return fields;
    }

    private static Map<String, Object> origin(ImpactOrigin origin) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("requestedId", origin.requestedId());
        entry.put("status", origin.status());
        putIfPresent(entry, "resolvedId", origin.resolvedId());
        if (origin.location() != null) {
            entry.put("location", ArtifactRefFactory.location(origin.location()));
        }
        putIfPresent(entry, "reachedBy", origin.reachedBy());
        if (origin.seededBy() != null) {
            List<Map<String, Object>> ranges = new ArrayList<>(origin.seededBy().size());
            for (SeedRange range : origin.seededBy()) {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("path", range.path());
                r.put("side", range.side());
                r.put("startLine", range.startLine());
                r.put("endLine", range.endLine());
                ranges.add(r);
            }
            entry.put("seededBy", ranges);
        }
        putIfPresent(entry, "seededByTotal", origin.seededByTotal());
        return entry;
    }

    private static Map<String, Object> diff(DiffSummary diff) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("baseCommit", diff.baseCommit());
        block.put("headCommit", diff.headCommit());
        block.put("changedFiles", diff.changedFiles());
        block.put("mappedFiles", diff.mappedFiles());
        block.put("unmappedFiles", diff.unmappedFiles());
        block.put("untrackedFiles", diff.untrackedFiles());
        if (!diff.untrackedPaths().isEmpty()) {
            block.put("untrackedPaths", diff.untrackedPaths());
        }
        block.put("seedCount", diff.seedCount());
        List<Map<String, Object>> unmapped = new ArrayList<>(diff.unmapped().size());
        for (UnmappedRegion region : diff.unmapped()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("path", region.path());
            putIfPresent(r, "side", region.side());
            putIfPresent(r, "startLine", region.startLine());
            putIfPresent(r, "endLine", region.endLine());
            r.put("reason", region.reason());
            putIfPresent(r, "typeId", region.typeId());
            unmapped.add(r);
        }
        block.put("unmapped", unmapped);
        block.put("unmappedTotal", diff.unmappedTotal());
        block.put("unmappedByReason", diff.unmappedByReason());
        if (diff.topFiles() != null) {
            List<Map<String, Object>> top = new ArrayList<>(diff.topFiles().size());
            for (FileSeedCount file : diff.topFiles()) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("path", file.path());
                f.put("seeds", file.seeds());
                top.add(f);
            }
            block.put("topFiles", top);
        }
        return block;
    }

    private static void putIfPresent(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }
}
