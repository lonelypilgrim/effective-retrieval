package io.effective.retrieval.core.api.model;

/**
 * Feature 296: stable cross-plugin contract literals for the feature-290 {@code role} curated field on
 * {@code config.property} artifacts. Core/index code MUST use these constants — never import the
 * package-private {@code PropertyRoleClassifier} in the properties plugin.
 */
public final class ConfigPropertyRoles {

    public static final String MESSAGE_BUNDLE = "message-bundle";

    private ConfigPropertyRoles() {
    }
}
