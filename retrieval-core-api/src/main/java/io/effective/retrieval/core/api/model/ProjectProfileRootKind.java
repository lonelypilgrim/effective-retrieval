package io.effective.retrieval.core.api.model;

/**
 * String-backed profile-root kind. Shared root kinds should use at least two
 * dot-separated segments, such as {@code java.source} or {@code resource.test}.
 */
public record ProjectProfileRootKind(String name) {
    public ProjectProfileRootKind {
        name = NamespacedName.requireValid(name, "project profile root kind");
    }

    public static ProjectProfileRootKind of(String name) {
        return new ProjectProfileRootKind(name);
    }
}
