package io.effective.retrieval.core.api.model.review;

/**
 * Feature 212 (RC1a): a compact member reference inside a {@link StructureRef}.
 *
 * @param artifactId member stable ID
 * @param name       member name
 * @param kind       member kind (namespaced)
 * @param sourceLine 1-based declaration line if known, else {@code null}
 */
public record MemberRef(String artifactId, String name, String kind, Integer sourceLine) {
    public MemberRef {
        artifactId = artifactId == null ? "" : artifactId.trim();
        name = name == null ? "" : name.trim();
        kind = kind == null ? "" : kind.trim();
    }
}
