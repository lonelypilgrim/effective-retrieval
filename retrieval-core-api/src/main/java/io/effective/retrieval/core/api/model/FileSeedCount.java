package io.effective.retrieval.core.api.model;

/** Feature 531 (FR-003): a file and the distinct seeds it produced, listed on an over-cap refusal. */
public record FileSeedCount(String path, int seeds) {
}
