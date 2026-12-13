package io.effective.retrieval.core.api.model.review;

import java.util.Map;

/**
 * Feature 212 (RC1a): a deterministic follow-up handle pointing at an existing tool for bounded
 * navigation (FR-014).
 *
 * @param tool   {@code impact} | {@code get_test_coverage} | {@code describe_artifact_structure} |
 *               {@code assemble_fix_context}
 * @param args   bounded argument map
 * @param reason why this next step is suggested
 */
public record FollowUp(String tool, Map<String, Object> args, String reason) {
    public FollowUp {
        tool = tool == null ? "" : tool.trim();
        args = Map.copyOf(args == null ? Map.of() : args);
        reason = reason == null ? "" : reason.trim();
    }
}
