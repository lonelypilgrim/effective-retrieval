package io.effective.retrieval.core.api.model;

public enum MatchPhase {
    EXACT,
    PROBE,
    /**
     * Feature 144: a deterministic whole-token match against a plugin-declared structured CONTENT
     * field value (see {@link SearchContentTokens}), e.g. a Liquibase changeset's created-table name.
     * Ranked above {@link #BM25} lexical matches and below the {@link #EXACT}/{@link #PROBE} identity
     * tiers — the query is a content value, not the artifact's identifier.
     */
    CONTENT,
    BM25,
    GRAPH
}
