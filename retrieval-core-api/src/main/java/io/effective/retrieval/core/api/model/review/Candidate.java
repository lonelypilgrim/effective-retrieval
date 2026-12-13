package io.effective.retrieval.core.api.model.review;

/**
 * Feature 212 (RC1a): one disambiguation candidate for an {@link Resolution#AMBIGUOUS} target.
 *
 * @param artifactId    candidate stable ID
 * @param kind          artifact kind (namespaced)
 * @param qualifiedName fully-qualified name (for human disambiguation)
 * @param sourcePath    evidence path (project-root-relative when known)
 * @param line          1-based declaration line if known, else {@code null}
 */
public record Candidate(
        String artifactId,
        String kind,
        String qualifiedName,
        String sourcePath,
        Integer line) {
    public Candidate {
        artifactId = artifactId == null ? "" : artifactId.trim();
        kind = kind == null ? "" : kind.trim();
        qualifiedName = qualifiedName == null ? "" : qualifiedName.trim();
        sourcePath = sourcePath == null ? "" : sourcePath.trim();
    }
}
