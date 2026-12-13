package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T018 (FR-030, RC-002) — flexmark parse → frontmatter map + ordered blocks with 1-based heading lines;
 * malformed/empty frontmatter handling. Exact lines + map.
 */
class MarkdownDocumentParserTest {

    @Test
    void headingLinesAre1BasedFromTheVerbatimSource() {
        String src = "# Title\n\nIntro paragraph.\n\n## Setup\n\nDo the setup.\n";
        MarkdownDocumentParser.ParsedDocument doc = MarkdownDocumentParser.parse(src);
        List<MarkdownDocumentParser.Block> headings = doc.blocks().stream()
                .filter(MarkdownDocumentParser.Block::isHeading).toList();
        assertThat(headings).hasSize(2);
        assertThat(headings.get(0).headingText()).isEqualTo("Title");
        assertThat(headings.get(0).line()).isEqualTo(1);
        assertThat(headings.get(1).headingText()).isEqualTo("Setup");
        assertThat(headings.get(1).line()).isEqualTo(5);
    }

    @Test
    void frontmatterIsParsedIntoAMap() {
        String src = "---\ntype: adr\nstatus: accepted\n---\n# Decision\n\nbody\n";
        MarkdownDocumentParser.ParsedDocument doc = MarkdownDocumentParser.parse(src);
        assertThat(doc.frontmatter()).containsEntry("type", "adr").containsEntry("status", "accepted");
        assertThat(doc.frontmatterMalformed()).isFalse();
        // Heading after the 4-line frontmatter block is on line 5.
        MarkdownDocumentParser.Block heading = doc.blocks().stream()
                .filter(MarkdownDocumentParser.Block::isHeading).findFirst().orElseThrow();
        assertThat(heading.headingText()).isEqualTo("Decision");
        assertThat(heading.line()).isEqualTo(5);
    }

    @Test
    void malformedFrontmatterIsTreatedAsNoneWithoutCrash() {
        // Unterminated --- block (no closing fence) — flexmark yields no usable keys.
        String src = "---\nnot really frontmatter\n# Heading\n\nbody\n";
        MarkdownDocumentParser.ParsedDocument doc = MarkdownDocumentParser.parse(src);
        assertThat(doc.frontmatter()).isEmpty();
        // Either flexmark recognized a (malformed) frontmatter node or it didn't; if it did, we flag it.
        if (doc.hasFrontmatterNode()) {
            assertThat(doc.frontmatterMalformed()).isTrue();
        }
    }

    @Test
    void terminatedNonMapFrontmatterIsDeterministicallyMalformed() {
        // A terminated --- block whose body is a non-map scalar: flexmark reliably yields a frontmatter
        // NODE with NO usable keys, so frontmatterMalformed() is true UNCONDITIONALLY (no if-guard).
        MarkdownDocumentParser.ParsedDocument doc = MarkdownDocumentParser.parse("---\n: : :\n---\n# H\n");
        assertThat(doc.hasFrontmatterNode()).isTrue();
        assertThat(doc.frontmatter()).isEmpty();
        assertThat(doc.frontmatterMalformed()).isTrue();
    }

    @Test
    void crlfYieldsTheSameHeadingLineAsLf() {
        String lf = "# Title\n\nIntro\n\n## Setup\n\nbody\n";
        String crlf = "# Title\r\n\r\nIntro\r\n\r\n## Setup\r\n\r\nbody\r\n";
        int lfLine = headingLine(lf, "Setup");
        int crlfLine = headingLine(crlf, "Setup");
        assertThat(crlfLine).isEqualTo(5).isEqualTo(lfLine);
    }

    @Test
    void inlineBacktickSpansAreCollectedButFencedBlocksAreNot() {
        String src = "# H\n\nUse `org.example.Foo` and `bar()`.\n\n```\nfenced `notARef` content\n```\n";
        MarkdownDocumentParser.ParsedDocument doc = MarkdownDocumentParser.parse(src);
        List<String> spans = doc.blocks().stream()
                .filter(b -> !b.isHeading())
                .flatMap(b -> b.inlineCodeSpans().stream())
                .toList();
        assertThat(spans).containsExactly("org.example.Foo", "bar()");
        assertThat(spans).doesNotContain("notARef");
    }

    @Test
    void emptySourceYieldsNoBlocksAndNoFrontmatter() {
        MarkdownDocumentParser.ParsedDocument doc = MarkdownDocumentParser.parse("");
        assertThat(doc.blocks()).isEmpty();
        assertThat(doc.frontmatter()).isEmpty();
        assertThat(doc.frontmatterMalformed()).isFalse();
    }

    @Test
    void frontmatterOnlyFileHasFrontmatterButNoProseBlocks() {
        MarkdownDocumentParser.ParsedDocument doc =
                MarkdownDocumentParser.parse("---\ntype: readme\n---\n");
        assertThat(doc.frontmatter()).containsEntry("type", "readme");
        assertThat(doc.blocks()).noneMatch(MarkdownDocumentParser.Block::isHeading);
    }

    @Test
    void multiValueTagsFrontmatterIsJoined() {
        MarkdownDocumentParser.ParsedDocument doc = MarkdownDocumentParser.parse(
                "---\ntags:\n  - jpa\n  - locking\n---\n# H\n\nbody\n");
        // flexmark yields a list for tags; the parser joins multi-value entries with commas.
        assertThat(doc.frontmatter().get("tags")).contains("jpa").contains("locking");
    }

    @Test
    void inlineCodeInListItemsIsCollected() {
        String src = "# H\n\n- use `org.example.A`\n- and `org.example.B`\n";
        List<String> spans = MarkdownDocumentParser.parse(src).blocks().stream()
                .filter(b -> !b.isHeading()).flatMap(b -> b.inlineCodeSpans().stream()).toList();
        assertThat(spans).contains("org.example.A", "org.example.B");
    }

    @Test
    void gfmTablesParseWithoutCorruptingHeadingsOrSpans() {
        String src = "# H\n\n| Col | `code_ref` |\n|-----|-----|\n| a | b |\n\n## Next\n\nbody\n";
        MarkdownDocumentParser.ParsedDocument doc = MarkdownDocumentParser.parse(src);
        // The two headings are still recognized at their lines.
        List<MarkdownDocumentParser.Block> headings = doc.blocks().stream()
                .filter(MarkdownDocumentParser.Block::isHeading).toList();
        assertThat(headings).extracting(MarkdownDocumentParser.Block::headingText)
                .containsExactly("H", "Next");
        // Inline code inside a table cell is still collected (it is an inline Code span, not fenced).
        List<String> spans = doc.blocks().stream().filter(b -> !b.isHeading())
                .flatMap(b -> b.inlineCodeSpans().stream()).toList();
        assertThat(spans).contains("code_ref");
    }

    @Test
    void fencedCodeBlockContentNeverBecomesAnInlineSpan() {
        String src = "# H\n\n```java\nString x = `notInline`;\n```\n\nProse `realInline`.\n";
        List<String> spans = MarkdownDocumentParser.parse(src).blocks().stream()
                .filter(b -> !b.isHeading()).flatMap(b -> b.inlineCodeSpans().stream()).toList();
        assertThat(spans).containsExactly("realInline");
    }

    @Test
    void h1ThroughH6LevelsAreReportedFromTheAst() {
        String src = "# One\n\n## Two\n\n### Three\n\n#### Four\n";
        List<MarkdownDocumentParser.Block> headings = MarkdownDocumentParser.parse(src).blocks()
                .stream().filter(MarkdownDocumentParser.Block::isHeading).toList();
        assertThat(headings).extracting(MarkdownDocumentParser.Block::level)
                .containsExactly(1, 2, 3, 4);
    }

    @Test
    void headingOffsetsAreAccurateMidDocumentWithMixedContent() {
        String src = "# A\n\npara1\n\n- item\n- item2\n\n## B\n\npara2\n\n### C\n\npara3\n";
        MarkdownDocumentParser.ParsedDocument doc = MarkdownDocumentParser.parse(src);
        assertThat(headingLineIn(doc, "A")).isEqualTo(1);
        assertThat(headingLineIn(doc, "B")).isEqualTo(8);
        assertThat(headingLineIn(doc, "C")).isEqualTo(12);
    }

    @Test
    void frontmatterStringValuesAreReadVerbatim() {
        String src = "---\ntype: adr\nstatus: accepted\ndate: 2026-06-08\n---\n# H\n\nbody\n";
        MarkdownDocumentParser.ParsedDocument doc = MarkdownDocumentParser.parse(src);
        assertThat(doc.frontmatter().get("type")).isEqualTo("adr");
        assertThat(doc.frontmatter().get("date")).isEqualTo("2026-06-08");
    }

    private static int headingLineIn(MarkdownDocumentParser.ParsedDocument doc, String text) {
        return doc.blocks().stream().filter(b -> b.isHeading() && b.headingText().equals(text))
                .findFirst().orElseThrow().line();
    }

    private static int headingLine(String src, String text) {
        return MarkdownDocumentParser.parse(src).blocks().stream()
                .filter(b -> b.isHeading() && b.headingText().equals(text))
                .findFirst().orElseThrow().line();
    }
}
