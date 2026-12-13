package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T017 (FR-003/FR-005/FR-021) — H1-H3 boundaries, the heading-path ancestor stack, {@code _preamble}/
 * {@code _root}, and H4+ folding. Exact section sets + heading paths.
 */
class DocSectionChunkerTest {

    private List<DocSectionChunker.Section> chunk(String src) {
        MarkdownDocumentParser.ParsedDocument doc = MarkdownDocumentParser.parse(src);
        return DocSectionChunker.chunk(doc.blocks(), 3, new HeadingSlugger(), base -> { });
    }

    @Test
    void headingPathIsTheJoinedAncestorChain() {
        String src = "# Architecture\n\n## Persistence\n\n### Optimistic Locking\n\nUse a version column.\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        DocSectionChunker.Section deepest = sections.stream()
                .filter(s -> s.slug().equals("optimistic-locking")).findFirst().orElseThrow();
        assertThat(deepest.headingPath()).isEqualTo("Architecture > Persistence > Optimistic Locking");
        assertThat(deepest.heading()).isEqualTo("Optimistic Locking");
        assertThat(deepest.body()).contains("version column");
    }

    @Test
    void siblingHeadingPopsTheStack() {
        String src = "# Top\n\n## A\n\nbodyA\n\n## B\n\nbodyB\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        DocSectionChunker.Section b = sections.stream().filter(s -> s.slug().equals("b"))
                .findFirst().orElseThrow();
        assertThat(b.headingPath()).isEqualTo("Top > B"); // A popped, not "Top > A > B"
    }

    @Test
    void preambleBeforeFirstHeadingBecomesPreambleSection() {
        String src = "Intro text before any heading.\n\n# First\n\nbody\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        assertThat(sections.get(0).slug()).isEqualTo("_preamble");
        assertThat(sections.get(0).heading()).isEmpty();
        assertThat(sections.get(0).lineApproximate()).isTrue();
        assertThat(sections.get(0).body()).contains("Intro text");
        assertThat(sections.get(1).slug()).isEqualTo("first");
    }

    @Test
    void noHeadingFileBecomesOneRootSection() {
        String src = "Just a paragraph.\n\nAnother paragraph.\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        assertThat(sections).hasSize(1);
        assertThat(sections.get(0).slug()).isEqualTo("_root");
        assertThat(sections.get(0).lineApproximate()).isTrue();
        assertThat(sections.get(0).line()).isEqualTo(1);
        assertThat(sections.get(0).body()).contains("Just a paragraph").contains("Another paragraph");
    }

    @Test
    void everySectionHasANonNullSlugAndHeadingPath() {
        String src = "intro\n\n# A\n\n## B\n\n### C\n\nbody\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        for (DocSectionChunker.Section s : sections) {
            assertThat(s.slug()).isNotBlank();
            assertThat(s.headingPath()).isNotNull();
        }
    }

    @Test
    void preambleAndRootAreMutuallyExclusive() {
        // A file with headings has a _preamble (if preamble content) but never a _root.
        List<DocSectionChunker.Section> withHeading = chunk("intro\n\n# A\n\nbody\n");
        assertThat(withHeading).extracting(DocSectionChunker.Section::slug).contains("_preamble", "a");
        assertThat(withHeading).extracting(DocSectionChunker.Section::slug).doesNotContain("_root");
        // A file with no heading has _root and never _preamble.
        List<DocSectionChunker.Section> noHeading = chunk("just text\n");
        assertThat(noHeading).extracting(DocSectionChunker.Section::slug).containsExactly("_root");
    }

    @Test
    void h1ToH3SkippingH2StillNestsCorrectly() {
        // H1 then H3 (no H2 between): the H3's path is H1 > H3 (the stack only holds the H1).
        String src = "# Top\n\nlead\n\n### Deep\n\ndeep body\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        DocSectionChunker.Section deep = sections.stream().filter(s -> s.slug().equals("deep"))
                .findFirst().orElseThrow();
        assertThat(deep.headingPath()).isEqualTo("Top > Deep");
    }

    @Test
    void configurableMaxHeadingDepthTwoFoldsH3() {
        String src = "# Top\n\n## Mid\n\n### Sub\n\nsub body\n";
        MarkdownDocumentParser.ParsedDocument doc = MarkdownDocumentParser.parse(src);
        List<DocSectionChunker.Section> sections =
                DocSectionChunker.chunk(doc.blocks(), 2, new HeadingSlugger(), base -> { });
        // With maxHeadingDepth=2, H3 "Sub" folds into the H2 "Mid" body.
        assertThat(sections).extracting(DocSectionChunker.Section::slug)
                .containsExactly("top", "mid");
        DocSectionChunker.Section mid = sections.get(1);
        assertThat(mid.body()).contains("Sub").contains("sub body");
    }

    @Test
    void consecutiveHeadingsWithNoBodyEachBecomeASection() {
        String src = "# A\n\n## B\n\n## C\n\nbody\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        assertThat(sections).extracting(DocSectionChunker.Section::slug)
                .containsExactly("a", "b", "c");
        // B has no body; C carries "body".
        DocSectionChunker.Section b = sections.get(1);
        assertThat(b.body()).isBlank();
        assertThat(sections.get(2).body()).contains("body");
    }

    @Test
    void preambleIsFlushedBeforeTheFirstHeadingNotMergedIntoIt() {
        String src = "preamble text\n\n# First\n\nfirst body\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        assertThat(sections.get(0).slug()).isEqualTo("_preamble");
        assertThat(sections.get(0).body()).contains("preamble text").doesNotContain("first body");
        assertThat(sections.get(1).body()).contains("first body").doesNotContain("preamble text");
    }

    @Test
    void onlyFrontmatterAndNoContentYieldsARootSection() {
        // After frontmatter removal there is no prose and no heading → one _root section (empty body).
        MarkdownDocumentParser.ParsedDocument doc =
                MarkdownDocumentParser.parse("---\ntype: readme\n---\n");
        List<DocSectionChunker.Section> sections =
                DocSectionChunker.chunk(doc.blocks(), 3, new HeadingSlugger(), base -> { });
        assertThat(sections).hasSize(1);
        assertThat(sections.get(0).slug()).isEqualTo("_root");
    }

    @Test
    void deeplyNestedThenSiblingPopsCorrectly() {
        String src = "# A\n\n## B\n\n### C\n\ncbody\n\n## D\n\ndbody\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        DocSectionChunker.Section d = sections.stream().filter(s -> s.slug().equals("d"))
                .findFirst().orElseThrow();
        assertThat(d.headingPath()).isEqualTo("A > D"); // B and C popped
    }

    @Test
    void inlineSpansAccumulateIntoTheOwningSection() {
        String src = "# H\n\nUse `a.B` here.\n\nAnd `c.D` there.\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        assertThat(sections.get(0).inlineCodeSpans()).containsExactly("a.B", "c.D");
    }

    @Test
    void multipleH4SiblingsAllFoldIntoTheEnclosingSection() {
        String src = "## Top\n\nlead\n\n#### A\n\nabody\n\n#### B\n\nbbody\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        assertThat(sections).hasSize(1);
        assertThat(sections.get(0).body()).contains("A").contains("abody").contains("B").contains("bbody");
    }

    @Test
    void firstHeadingAtH2EstablishesTheRootOfThePath() {
        String src = "## Only\n\nbody\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        assertThat(sections.get(0).headingPath()).isEqualTo("Only");
    }

    @Test
    void bodyAcrossMultipleBlocksIsConcatenated() {
        String src = "# H\n\npara one\n\npara two\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        assertThat(sections.get(0).body()).contains("para one").contains("para two");
    }

    @Test
    void h4AndDeeperFoldIntoTheNearestInScopeSectionBody() {
        String src = "## Top\n\nlead\n\n#### Deep\n\ndeep body\n";
        List<DocSectionChunker.Section> sections = chunk(src);
        assertThat(sections).hasSize(1);
        DocSectionChunker.Section top = sections.get(0);
        assertThat(top.slug()).isEqualTo("top");
        // The H4 heading text and its body fold into the H2 section body — NOT a separate artifact.
        assertThat(top.body()).contains("Deep").contains("deep body");
        assertThat(sections).noneMatch(s -> s.slug().equals("deep"));
    }
}
