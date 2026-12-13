package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.SearchContentTokens;
import io.effective.retrieval.core.api.model.SearchWeightedFields;
import org.junit.jupiter.api.Test;

/**
 * Feature 092 (T005): the three new BM25F weighted analyzed-field names and the three generic SDK
 * field-key constants are distinct from every existing index field name and from each other. Guards
 * FR-016 (no collision with the CONTENT-tier token field) and FR-014 (disjoint from SEARCHABLE_TEXT)
 * with EXACT-string assertions.
 */
class LuceneIndexSchemaTest {

    @Test
    void weightedFieldNamesHaveTheExactExpectedValues() {
        assertThat(LuceneIndexSchema.HEADING_TEXT).isEqualTo("headingText");
        assertThat(LuceneIndexSchema.BODY_TEXT).isEqualTo("bodyText");
        assertThat(LuceneIndexSchema.CODE_REFS_TEXT).isEqualTo("codeRefsText");
    }

    @Test
    void weightedFieldNamesAreDistinctFromEachOther() {
        assertThat(LuceneIndexSchema.HEADING_TEXT)
                .isNotEqualTo(LuceneIndexSchema.BODY_TEXT)
                .isNotEqualTo(LuceneIndexSchema.CODE_REFS_TEXT);
        assertThat(LuceneIndexSchema.BODY_TEXT).isNotEqualTo(LuceneIndexSchema.CODE_REFS_TEXT);
    }

    @Test
    void weightedFieldNamesAreDisjointFromSearchableTextAndContentTokenFields() {
        // FR-014: bodyText holds the same string as searchableText but MUST be a SEPARATE field so the
        // BM25F query (which targets bodyText only) does not double-count via the retained searchableText.
        assertThat(LuceneIndexSchema.BODY_TEXT).isNotEqualTo(LuceneIndexSchema.SEARCHABLE_TEXT);
        assertThat(LuceneIndexSchema.HEADING_TEXT).isNotEqualTo(LuceneIndexSchema.SEARCHABLE_TEXT);
        assertThat(LuceneIndexSchema.CODE_REFS_TEXT).isNotEqualTo(LuceneIndexSchema.SEARCHABLE_TEXT);
        // FR-016: never collide with the CONTENT-tier token field (no CONTENT-tier leak).
        assertThat(LuceneIndexSchema.HEADING_TEXT).isNotEqualTo(LuceneIndexSchema.CONTENT_TOKEN_NORMALIZED);
        assertThat(LuceneIndexSchema.BODY_TEXT).isNotEqualTo(LuceneIndexSchema.CONTENT_TOKEN_NORMALIZED);
        assertThat(LuceneIndexSchema.CODE_REFS_TEXT).isNotEqualTo(LuceneIndexSchema.CONTENT_TOKEN_NORMALIZED);
        assertThat(LuceneIndexSchema.CODE_REFS_TEXT)
                .isNotEqualTo(LuceneIndexSchema.DEFINING_CONTENT_TOKEN_NORMALIZED);
    }

    @Test
    void weightedFieldNamesDoNotCollideWithAnyDocOrIdentifierField() {
        // FR-008: the weighted fields must NOT be the identifier fields (identifier matching stays in
        // EXACT/PROBE). Also assert no collision with the stored doc keyword sources they DERIVE from.
        String[] reserved = {
                LuceneIndexSchema.ID, LuceneIndexSchema.ID_NORMALIZED, LuceneIndexSchema.NAME,
                LuceneIndexSchema.NAME_NORMALIZED, LuceneIndexSchema.QUALIFIED_NAME,
                LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED, LuceneIndexSchema.SUMMARY,
                LuceneIndexSchema.DOC_HEADING, LuceneIndexSchema.DOC_HEADING_PATH,
                LuceneIndexSchema.DOC_CODE_REFS, LuceneIndexSchema.DOC_BODY,
        };
        for (String name : reserved) {
            assertThat(name)
                    .isNotEqualTo(LuceneIndexSchema.HEADING_TEXT)
                    .isNotEqualTo(LuceneIndexSchema.BODY_TEXT)
                    .isNotEqualTo(LuceneIndexSchema.CODE_REFS_TEXT);
        }
    }

    @Test
    void sdkWeightedFieldKeysAreDisjointFromContentTokenKeys() {
        // FR-016: the generic plugin-facing keys must stay strictly disjoint from the CONTENT-tier keys.
        assertThat(SearchWeightedFields.HEADING).isEqualTo("searchHeading");
        assertThat(SearchWeightedFields.BODY).isEqualTo("searchBody");
        assertThat(SearchWeightedFields.CODE_REFS).isEqualTo("searchCodeRefs");
        String[] contentKeys = {
                SearchContentTokens.FIELD, SearchContentTokens.DEFINING_FIELD,
                SearchContentTokens.SOURCE_STATUS_FIELD,
        };
        for (String key : contentKeys) {
            assertThat(key)
                    .isNotEqualTo(SearchWeightedFields.HEADING)
                    .isNotEqualTo(SearchWeightedFields.BODY)
                    .isNotEqualTo(SearchWeightedFields.CODE_REFS);
        }
        // And the SDK keys are distinct from each other.
        assertThat(SearchWeightedFields.HEADING)
                .isNotEqualTo(SearchWeightedFields.BODY)
                .isNotEqualTo(SearchWeightedFields.CODE_REFS);
        assertThat(SearchWeightedFields.BODY).isNotEqualTo(SearchWeightedFields.CODE_REFS);
    }
}
