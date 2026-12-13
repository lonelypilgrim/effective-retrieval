package io.effective.retrieval.core.api.model;

/**
 * Feature 144: the generic, plugin-agnostic field key under which a plugin MAY publish an artifact's
 * deterministically-searchable structured CONTENT tokens.
 *
 * <p>A plugin puts a {@code List<String>} of content tokens under {@link #FIELD} in an
 * {@link Artifact}'s {@code fields()} map. The values are FACTUAL structured content of the artifact
 * that are NOT part of its name/qualifiedName — for example the table names a Liquibase changeset
 * creates. The Lucene index layer reads this generic key for every artifact (exactly as it reads
 * {@link ArchitecturalRole#FIELD}) and indexes each value so that a query token equal (whole-token,
 * case-insensitive) to a content value matches the artifact deterministically at
 * {@link MatchPhase#CONTENT} — instead of falling through to a BM25 lexical match.
 *
 * <p>Plugin-first: core/index know only this generic key and the generic indexed field; they hold no
 * knowledge of which plugin or kind produced the tokens. A plugin that declares no content tokens is
 * unaffected.
 */
public final class SearchContentTokens {

    /** Field key for the {@code List<String>} of searchable structured content tokens. */
    public static final String FIELD = "searchContentTokens";

    /**
     * Feature 146: field key for the {@code List<String>} subset of {@link #FIELD} content tokens for
     * which THIS artifact is the authoritative <b>definition</b> (vs. a mere reference). A token present
     * under {@link #FIELD} but absent here is a reference-only token. The index layer reads this generic
     * key exactly as it reads {@link #FIELD} and stores it so a CONTENT match can be classified
     * {@link ContentMatchRole#DEFINES} vs {@link ContentMatchRole#REFERENCES} by set-membership of the
     * matched value — without core/index knowing which plugin or kind produced it. Example: a Liquibase
     * changeset publishes the table names it CREATES here (a subset of the created∪referenced union it
     * publishes under {@link #FIELD}).
     */
    public static final String DEFINING_FIELD = "searchDefiningContentTokens";

    /**
     * Feature 148: optional field key for a plugin-published {@link ContentSourceStatus} value that
     * classifies the source of the structured CONTENT evidence. Core and index layers consume only this
     * generic value; plugin-specific generated-file rules remain in the plugin.
     */
    public static final String SOURCE_STATUS_FIELD = "searchContentSourceStatus";

    private SearchContentTokens() {
    }
}
