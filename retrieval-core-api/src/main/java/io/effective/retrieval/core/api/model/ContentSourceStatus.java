package io.effective.retrieval.core.api.model;

/**
 * Feature 148: plugin-published source classification for a {@link MatchPhase#CONTENT} search result.
 *
 * <p>{@link #PRIMARY} means the plugin declared the content source primary/non-generated for the
 * feature's ranking policy; it is not proof of human authorship. {@link #GENERATED} means the plugin
 * found an explicit generated-source marker. {@link #UNSPECIFIED} preserves compatibility for artifacts
 * and indexes that do not publish source status.
 */
public enum ContentSourceStatus {
    PRIMARY,
    GENERATED,
    UNSPECIFIED
}
