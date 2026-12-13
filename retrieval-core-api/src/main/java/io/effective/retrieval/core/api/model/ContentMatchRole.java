package io.effective.retrieval.core.api.model;

/**
 * Feature 146: the relationship of a {@link MatchPhase#CONTENT} search result to the matched content
 * entity (e.g. a Liquibase changeset's relationship to the matched table).
 *
 * <p>{@link #DEFINES} means the matched artifact is the authoritative definition of the matched entity
 * (a changeset that creates the table); {@link #REFERENCES} means it only touches the entity (alters,
 * indexes, constrains, renames, or loads data). Within the score-tied CONTENT tier, {@code DEFINES}
 * sorts strictly before {@code REFERENCES} so the defining artifact surfaces first.
 *
 * <p>Plugin-agnostic: this is generic search-result evidence. The role is authoritative from a stored,
 * plugin-published per-entity set (see {@link SearchContentTokens#DEFINING_FIELD}); core/index classify
 * by set-membership and never re-derive it from framework internals.
 */
public enum ContentMatchRole {
    DEFINES,
    REFERENCES
}
