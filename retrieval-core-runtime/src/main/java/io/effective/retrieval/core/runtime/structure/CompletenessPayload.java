package io.effective.retrieval.core.runtime.structure;

import io.effective.retrieval.core.api.model.structure.CompletenessView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 339 — renders {@link CompletenessView} into its wire map.
 *
 * <p>Unlike {@code UncertaintyPayload}, which lives in {@code retrieval-mcp}, this sits in core-runtime:
 * two of the six emit sites ({@code assemble_related_context}, {@code assemble_review_context}) build their
 * JSON inside core-runtime and cannot see the MCP module, so an MCP-side helper could not serve all six.
 * One renderer for every surface is the point — it is what stops six sites drifting on key order.
 *
 * <p>Returns {@code null} for a null view so every caller omits the key entirely on the silence path
 * (FR-004/FR-008). Callers must not substitute an empty map: {@code ResponseJson} strips empty maps from
 * map entries, so <code>{}</code> would vanish and be indistinguishable from silence — but only after
 * having been written, which is the sort of difference that survives review and then surprises someone.
 */
public final class CompletenessPayload {

    private CompletenessPayload() {
    }

    /** @return the wire map, or null when {@code view} is null (caller omits the key). */
    public static Map<String, Object> of(CompletenessView view) {
        if (view == null) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("state", view.state().token());
        if (!view.bounds().isEmpty()) {
            List<Map<String, Object>> bounds = new ArrayList<>();
            for (CompletenessView.BoundRef bound : view.bounds()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", bound.name());
                entry.put("limit", bound.limit());
                entry.put("relaxable", bound.relaxable());
                // Feature 385: written ONLY when present. Every bound feature 339 already emits leaves
                // both null, so those six surfaces serialize exactly as they did — an unconditional key
                // would change bytes on wires this feature never touches.
                if (bound.retained() != null) {
                    entry.put("retained", bound.retained());
                }
                if (bound.dropped() != null) {
                    entry.put("dropped", bound.dropped());
                }
                if (bound.minimumMatchingNameLength() != null) {
                    entry.put("minimumMatchingNameLength", bound.minimumMatchingNameLength());
                }
                bounds.add(entry);
            }
            payload.put("bounds", bounds);
        }
        // Omitted (not null, not "open") when the type scope was empty — FR-015.
        if (view.posture() != null) {
            payload.put("posture", view.posture());
        }
        return payload;
    }
}
