package io.effective.retrieval.core.api.plugin;

import java.util.List;

public interface RoleClassifier {
    String id();

    List<String> supportedRoles();

    RoleClassificationResult classify(RoleClassificationContext context);

    /**
     * Feature 116 — when {@code true}, this classifier is also consulted for artifacts/links it did
     * NOT produce (FOREIGN records), so a framework plugin can contribute a role for, e.g., a
     * {@code java.class} produced by the {@code java-source} plugin based on the framework annotations
     * the Java extractor already recorded. Default {@code false}: a classifier runs only on records
     * whose producer is its own plugin (the historical contract).
     *
     * <p>Cross-classifier role conflicts (the producer's classifier and a foreign classifier returning
     * DIFFERENT roles for one record) are resolved deterministically by an architectural-role precedence
     * in the core role-assignment, NOT by the intra-plugin AMBIGUOUS path.
     */
    default boolean appliesToForeignArtifacts() {
        return false;
    }
}
