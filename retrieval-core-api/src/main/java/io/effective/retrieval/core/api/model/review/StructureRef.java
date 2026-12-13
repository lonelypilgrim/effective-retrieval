package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 212 (RC1a): a compact projection of {@code ArtifactStructure} (the
 * {@code describe_artifact_structure} read model) for a review target.
 *
 * @param artifactId    the subject stable ID
 * @param kind          subject kind (namespaced)
 * @param qualifiedName subject fully-qualified name
 * @param sourcePath    project-root-relative source path
 * @param sourceLine    1-based declaration line if known, else {@code null}
 * @param members       bounded member list
 * @param truncated     true when members were omitted by the cap
 * @param omittedCount  exact count of omitted members
 */
public record StructureRef(
        String artifactId,
        String kind,
        String qualifiedName,
        String sourcePath,
        Integer sourceLine,
        List<MemberRef> members,
        boolean truncated,
        int omittedCount) {
    public StructureRef {
        artifactId = artifactId == null ? "" : artifactId.trim();
        kind = kind == null ? "" : kind.trim();
        qualifiedName = qualifiedName == null ? "" : qualifiedName.trim();
        sourcePath = sourcePath == null ? "" : sourcePath.trim();
        members = List.copyOf(members == null ? List.of() : members);
    }
}
