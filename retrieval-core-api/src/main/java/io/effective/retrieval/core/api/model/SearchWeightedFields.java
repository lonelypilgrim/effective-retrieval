package io.effective.retrieval.core.api.model;

/**
 * Feature 092 (BM25F): the generic, plugin-agnostic field keys under which a plugin MAY route an
 * artifact's already-extracted structured text into the BM25-tier <b>weighted analyzed fields</b>
 * (heading / body / code references). These are the field-aware-scoring analogue of
 * {@link SearchContentTokens#FIELD}: the index/search layer reads them generically and fans each
 * query token across the weighted Lucene fields with per-field boosts (heading weighted highest),
 * so a heading/code-reference term outranks an incidental body mention <em>within</em> the BM25 tier.
 *
 * <p><b>Generic extension seam.</b> v1 derives the weighted-field content directly from the existing
 * stored doc keys (heading/headingPath/codeRefs from features 160/161, plus the artifact's
 * searchableText for body), so no plugin needs to populate these keys today. They EXIST so any future
 * plugin (not only Javadoc/Markdown) can route content into the weighted fields without coupling core
 * search to a plugin (FR-004).
 *
 * <p><b>Disjointness invariant (FR-016).</b> These keys MUST stay strictly disjoint from
 * {@link SearchContentTokens#FIELD} / {@link SearchContentTokens#DEFINING_FIELD} /
 * {@link SearchContentTokens#SOURCE_STATUS_FIELD}: weighted content feeds ONLY the BM25 analyzed
 * query path and MUST NEVER route into the {@code contentTokenNormalized} field that drives
 * {@link MatchPhase#CONTENT}. A query over weighted content therefore never resolves at the CONTENT
 * tier through these keys.
 */
public final class SearchWeightedFields {

    /** Plugin-facing key routing content into the BM25-weighted {@code headingText} field. */
    public static final String HEADING = "searchHeading";

    /** Plugin-facing key routing content into the BM25-weighted {@code bodyText} field. */
    public static final String BODY = "searchBody";

    /** Plugin-facing key routing content into the BM25-weighted {@code codeRefsText} field. */
    public static final String CODE_REFS = "searchCodeRefs";

    private SearchWeightedFields() {
    }
}
