package io.effective.retrieval.core.api.model;

/**
 * Feature 531 (FR-007): a changed region that seeded an origin. {@code side} is {@code BASE} or {@code HEAD};
 * lines are 1-based and inclusive. A zero-width point has {@code startLine == endLine} (its anchor line).
 */
public record SeedRange(String path, String side, int startLine, int endLine) {
}
