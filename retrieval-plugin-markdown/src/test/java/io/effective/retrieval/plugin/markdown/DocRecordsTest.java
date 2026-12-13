package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Coverage for the classifier input/output records {@link DocRule} and {@link DocMetadata}: the
 * {@code matches} helper (null-safety, glob), and the {@code excludedMarker} factory shape.
 */
class DocRecordsTest {

    @Test
    void docRuleMatchesUsesTheCompiledGlob() {
        DocRule rule = new DocRule("docs/adr/**", new AntPathMatcher("docs/adr/**"), DocKind.ADR, null,
                false, null, false);
        assertThat(rule.matches("docs/adr/0001.md")).isTrue();
        assertThat(rule.matches("docs/guides/g.md")).isFalse();
        assertThat(rule.matches(null)).isFalse();
        assertThat(rule.kind()).isEqualTo(DocKind.ADR);
    }

    @Test
    void docRuleMatchesIsFalseWhenMatcherIsNull() {
        DocRule rule = new DocRule("x", null, null, null, false, null, false);
        assertThat(rule.matches("anything")).isFalse();
    }

    @Test
    void excludedMarkerIsAnExcludedMetadataWithSafeDefaults() {
        DocMetadata m = DocMetadata.excludedMarker();
        assertThat(m.excluded()).isTrue();
        assertThat(m.kind()).isEqualTo(DocKind.UNKNOWN);
        assertThat(m.status()).isEqualTo(DocStatus.ACTIVE);
        assertThat(m.trust()).isEqualTo(DocTrust.INFORMATIONAL);
        assertThat(m.docTags()).isEmpty();
        assertThat(m.supersededByTargetPath()).isNull();
    }

    @Test
    void docMetadataPreservesLiteralsDistinctFromEnums() {
        DocMetadata m = new DocMetadata(DocKind.UNKNOWN, "videoguide", DocStatus.ACTIVE, "wip",
                DocTrust.INFORMATIONAL, null, "2026-06-08", List.of("a", "b"), false);
        assertThat(m.kindLiteral()).isEqualTo("videoguide");
        assertThat(m.statusLiteral()).isEqualTo("wip");
        assertThat(m.kind()).isEqualTo(DocKind.UNKNOWN);
        assertThat(m.docTags()).containsExactly("a", "b");
    }

    @Test
    void docRuleRetainsAllNullableFields() {
        DocRule rule = new DocRule("docs/**", new AntPathMatcher("docs/**"), DocKind.GUIDE,
                DocStatus.ACTIVE, true, DocStatus.DRAFT, false);
        assertThat(rule.pattern()).isEqualTo("docs/**");
        assertThat(rule.kind()).isEqualTo(DocKind.GUIDE);
        assertThat(rule.status()).isEqualTo(DocStatus.ACTIVE);
        assertThat(rule.docStatusFromFrontmatter()).isTrue();
        assertThat(rule.docStatusDefault()).isEqualTo(DocStatus.DRAFT);
        assertThat(rule.exclude()).isFalse();
    }

    @Test
    void aRuleMayHaveAllNullableFieldsNull() {
        DocRule rule = new DocRule("docs/**", new AntPathMatcher("docs/**"), null, null, false, null,
                false);
        assertThat(rule.kind()).isNull();
        assertThat(rule.status()).isNull();
        assertThat(rule.docStatusDefault()).isNull();
    }
}
