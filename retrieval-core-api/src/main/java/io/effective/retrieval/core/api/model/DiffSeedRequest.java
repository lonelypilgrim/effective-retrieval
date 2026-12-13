package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Feature 531 (FR-010..FR-012): a {@code seedsFromDiff} request. {@code null} means the caller omitted the value; a
 * present-but-blank ref is kept as given so FR-011 can refuse it (a present-empty value is not an omission).
 *
 * @param baseRef   the base ref, {@code null} = omitted ({@code HEAD})
 * @param headRef   the head ref, {@code null} = omitted (the working tree; never rev-parsed)
 * @param diffPaths project-root-relative path prefixes, {@code null} = omitted
 */
public record DiffSeedRequest(String baseRef, String headRef, List<String> diffPaths) {
    public DiffSeedRequest {
        diffPaths = diffPaths == null ? null : List.copyOf(diffPaths);
    }
}
