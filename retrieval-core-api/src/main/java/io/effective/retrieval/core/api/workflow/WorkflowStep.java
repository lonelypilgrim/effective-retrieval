package io.effective.retrieval.core.api.workflow;

import io.effective.retrieval.core.api.model.NamespacedName;
import java.util.List;
import java.util.Map;

public record WorkflowStep(
        String id,
        String title,
        String purpose,
        List<String> dependsOn,
        List<String> surfaceCapabilityIds,
        String canonicalTool,
        String pluginTool,
        List<String> artifactKinds,
        List<String> linkTypes,
        Map<String, Object> inputHints,
        List<String> expectedOutputs,
        List<String> evidenceExpectations,
        List<RecoveryHint> fallbackHints,
        WorkflowBounds defaultControls,
        double score,
        int rank
) {
    public WorkflowStep(
            String id,
            String title,
            String purpose,
            List<String> dependsOn,
            List<String> surfaceCapabilityIds,
            String canonicalTool,
            String pluginTool,
            Map<String, Object> inputHints,
            List<String> expectedOutputs,
            List<String> evidenceExpectations,
            List<RecoveryHint> fallbackHints,
            WorkflowBounds defaultControls,
            double score,
            int rank
    ) {
        this(id, title, purpose, dependsOn, surfaceCapabilityIds, canonicalTool, pluginTool, List.of(), List.of(),
                inputHints, expectedOutputs, evidenceExpectations, fallbackHints, defaultControls, score, rank);
    }

    public WorkflowStep {
        id = NamespacedName.requireValid(id, "workflow step id");
        title = required(title, "title");
        purpose = required(purpose, "purpose");
        dependsOn = List.copyOf(dependsOn == null ? List.of() : dependsOn);
        surfaceCapabilityIds = List.copyOf(surfaceCapabilityIds == null ? List.of() : surfaceCapabilityIds);
        artifactKinds = List.copyOf(artifactKinds == null ? List.of() : artifactKinds);
        linkTypes = List.copyOf(linkTypes == null ? List.of() : linkTypes);
        inputHints = Map.copyOf(inputHints == null ? Map.of() : inputHints);
        expectedOutputs = List.copyOf(expectedOutputs == null ? List.of() : expectedOutputs);
        evidenceExpectations = List.copyOf(evidenceExpectations == null ? List.of() : evidenceExpectations);
        fallbackHints = List.copyOf(fallbackHints == null ? List.of() : fallbackHints);
        defaultControls = defaultControls == null ? WorkflowBounds.defaults() : defaultControls;
        if ((canonicalTool == null || canonicalTool.isBlank()) && (pluginTool == null || pluginTool.isBlank())) {
            throw new IllegalArgumentException("workflow step requires canonicalTool or pluginTool");
        }
        if (score < 0.0 || score > 1.0) {
            throw new IllegalArgumentException("score must be normalized");
        }
        rank = rank < 1 ? 1 : rank;
    }

    public WorkflowStep withRank(int rank) {
        return new WorkflowStep(id, title, purpose, dependsOn, surfaceCapabilityIds, canonicalTool, pluginTool,
                artifactKinds, linkTypes, inputHints, expectedOutputs, evidenceExpectations, fallbackHints,
                defaultControls, score, rank);
    }

    /**
     * Feature 139: set the final 1-based {@code rank} and its deterministic structural {@code score}
     * together, so a step's score never drifts out of sync with its rank.
     */
    public WorkflowStep withRankAndScore(int rank, double score) {
        return new WorkflowStep(id, title, purpose, dependsOn, surfaceCapabilityIds, canonicalTool, pluginTool,
                artifactKinds, linkTypes, inputHints, expectedOutputs, evidenceExpectations, fallbackHints,
                defaultControls, score, rank);
    }

    /** Feature 139: return a copy carrying the given input hints (subject argument handoff). */
    public WorkflowStep withInputHints(Map<String, Object> inputHints) {
        return new WorkflowStep(id, title, purpose, dependsOn, surfaceCapabilityIds, canonicalTool, pluginTool,
                artifactKinds, linkTypes, inputHints, expectedOutputs, evidenceExpectations, fallbackHints,
                defaultControls, score, rank);
    }

    /**
     * Feature 139: the single source of the structural-relevance score formula {@code 1.0 / rank}.
     * Normalized to {@code (0, 1]} for {@code rank >= 1}, strictly decreasing along the recommended
     * order. Shared by the composer and the response builder so the formula lives in exactly one place.
     */
    public static double structuralScore(int rank) {
        return 1.0 / rank;
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
