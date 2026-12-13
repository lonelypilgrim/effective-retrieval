package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import org.junit.jupiter.api.Test;

/**
 * T021 (FR-023) — section/file char-cap truncation → {@code contentTruncated=true} +
 * {@code markdown.content_truncated}; per-file byte cap → skip + {@code markdown.file_too_large}.
 */
class MarkdownContentBoundsTest {

    @Test
    void collapseAndHardCutAtCap() {
        MarkdownContentBounds.Bounded b = MarkdownContentBounds.bound("a   b\n\nc", 3);
        assertThat(b.text()).isEqualTo("a b"); // collapsed then cut to 3
        assertThat(b.truncated()).isTrue();
    }

    @Test
    void underCapIsNotTruncated() {
        MarkdownContentBounds.Bounded b = MarkdownContentBounds.bound("short", 100);
        assertThat(b.text()).isEqualTo("short");
        assertThat(b.truncated()).isFalse();
    }

    @Test
    void sectionBodyOverCapTruncatesAndEmitsDiagnostic() {
        MarkdownConfig config = new MarkdownConfigBuilder().sectionCap(5).build();
        String src = "# H\n\nThis body is definitely longer than five characters.\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/big.md", src, config);
        Artifact section = r.byId("doc.section:docs/guides/big.md#h");
        assertThat(((String) section.fields().get("docBody")).length()).isEqualTo(5);
        assertThat(section.fields().get("contentTruncated")).isEqualTo(true);
        assertThat(r.codes()).contains("markdown.content_truncated");
    }

    @Test
    void nullInputYieldsEmptyNonTruncated() {
        MarkdownContentBounds.Bounded b = MarkdownContentBounds.bound(null, 100);
        assertThat(b.text()).isEqualTo("");
        assertThat(b.truncated()).isFalse();
    }

    @Test
    void nonPositiveCapDisablesCapping() {
        MarkdownContentBounds.Bounded b = MarkdownContentBounds.bound("a   long   text", 0);
        assertThat(b.text()).isEqualTo("a long text"); // collapsed but not cut
        assertThat(b.truncated()).isFalse();
    }

    @Test
    void exactlyAtCapIsNotTruncated() {
        MarkdownContentBounds.Bounded b = MarkdownContentBounds.bound("abc", 3);
        assertThat(b.text()).isEqualTo("abc");
        assertThat(b.truncated()).isFalse();
    }

    @Test
    void fileBodyOverCapTruncatesWithDiagnostic() {
        MarkdownConfig config = new MarkdownConfigBuilder().fileCap(4).build();
        String src = "# H\n\nThis whole-file body exceeds the four-char cap.\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/fb.md", src, config);
        Artifact file = r.byId("doc.file:docs/guides/fb.md");
        assertThat(((String) file.fields().get("docBody")).length()).isEqualTo(4);
        assertThat(file.fields().get("contentTruncated")).isEqualTo(true);
        assertThat(r.codes()).contains("markdown.content_truncated");
    }

    @Test
    void fileExceedingByteCapIsSkippedWithDiagnostic() {
        MarkdownConfig config = new MarkdownConfigBuilder().byteCap(3L).build();
        MarkdownTestSupport.Extracted r =
                MarkdownTestSupport.extract("docs/guides/huge.md", "# Heading\n\nbody\n", config);
        assertThat(r.artifacts()).isEmpty();
        assertThat(r.codes()).containsExactly("markdown.file_too_large");
    }

    @Test
    void truncationDiagnosticRecordsTheCap() {
        MarkdownConfig config = new MarkdownConfigBuilder().sectionCap(5).build();
        var diags = MarkdownTestSupport.extract("docs/guides/t.md",
                "# H\n\nThis is much longer than five.\n", config).diagnostics();
        var truncated = diags.stream().filter(d -> d.code().equals("markdown.content_truncated"))
                .findFirst().orElseThrow();
        assertThat(truncated.details()).containsEntry("cap", 5);
    }

    @Test
    void whitespaceOnlyBodyCollapsesToEmpty() {
        MarkdownContentBounds.Bounded b = MarkdownContentBounds.bound("   \n\n  \t ", 100);
        assertThat(b.text()).isEqualTo("");
        assertThat(b.truncated()).isFalse();
    }

    @Test
    void fileWithinBothCapsIsNotTruncated() {
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/ok.md",
                "# H\n\nshort body\n");
        assertThat(r.byId("doc.section:docs/guides/ok.md#h").fields().get("contentTruncated"))
                .isEqualTo(false);
        assertThat(r.codes()).doesNotContain("markdown.content_truncated");
    }

    @Test
    void boundedRecordExposesTextAndTruncatedFlag() {
        MarkdownContentBounds.Bounded b = MarkdownContentBounds.bound("abcdef", 3);
        assertThat(b.text()).isEqualTo("abc");
        assertThat(b.truncated()).isTrue();
        MarkdownContentBounds.Bounded ok = MarkdownContentBounds.bound("ab", 3);
        assertThat(ok.text()).isEqualTo("ab");
        assertThat(ok.truncated()).isFalse();
    }
}
