package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T020 (FR-006) — every section of a file gets an EXACT {@code doc.file --doc.contains--> doc.section}
 * link with exact source/target ids + EXACT confidence + heading-line evidence.
 */
class ContainsLinkerTest {

    @Test
    void everySectionGetsAnExactContainsLink() {
        String src = "# Title\n\nintro\n\n## A\n\nbodyA\n\n## B\n\nbodyB\n";
        List<Artifact> artifacts = MarkdownTestSupport.extract("docs/guides/x.md", src).artifacts();
        List<Link> links = ContainsLinker.extract(artifacts);

        List<Artifact> sections = artifacts.stream()
                .filter(a -> a.kind().equals("doc.section")).toList();
        assertThat(links).hasSize(sections.size());
        for (Link link : links) {
            assertThat(link.type()).isEqualTo("doc.contains");
            assertThat(link.sourceId()).isEqualTo("doc.file:docs/guides/x.md");
            assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
            assertThat(link.evidence().get(0).producer()).isEqualTo("markdown");
        }
        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(
                "doc.section:docs/guides/x.md#title",
                "doc.section:docs/guides/x.md#a",
                "doc.section:docs/guides/x.md#b");
    }

    @Test
    void containsLinksAreIdSortedAndUnique() {
        String src = "# A\n\n## B\n\n## C\n\nbody\n";
        List<Artifact> artifacts = MarkdownTestSupport.extract("docs/g.md", src).artifacts();
        List<Link> links = ContainsLinker.extract(artifacts);
        assertThat(links).extracting(Link::id).isSorted();
        assertThat(links.stream().map(Link::id).distinct().count()).isEqualTo(links.size());
    }

    @Test
    void aSectionWithoutAMatchingFileGetsNoContainsLink() {
        // An orphan doc.section (no doc.file in the snapshot) → no contains link.
        List<Artifact> orphan = List.of(JavaFixtures.docSection("doc.section:docs/x.md#h", List.of()));
        assertThat(ContainsLinker.extract(orphan)).isEmpty();
    }

    @Test
    void containsLinkCarriesTheSectionHeadingLine() {
        String src = "# Title\n\nintro\n\n## Setup\n\nbody\n"; // ## Setup on line 5
        List<Artifact> artifacts = MarkdownTestSupport.extract("README.md", src).artifacts();
        Link setupLink = ContainsLinker.extract(artifacts).stream()
                .filter(l -> l.targetId().equals("doc.section:README.md#setup"))
                .findFirst().orElseThrow();
        assertThat(setupLink.evidence().get(0).lineStart()).isEqualTo(5);
    }

    @Test
    void containsLinkIdEncodesSourceTypeAndTarget() {
        List<Artifact> artifacts = MarkdownTestSupport.extract("docs/g.md", "# H\n\nbody\n").artifacts();
        Link link = ContainsLinker.extract(artifacts).get(0);
        assertThat(link.id()).isEqualTo(
                "doc.file:docs/g.md:doc.contains:doc.section:docs/g.md#h");
        assertThat(link.producer()).isEqualTo("markdown");
        assertThat(link.generationId()).isEqualTo("graph-1");
    }

    @Test
    void noHeadingFileStillGetsAContainsLinkToItsRootSection() {
        List<Artifact> artifacts = MarkdownTestSupport.extract("docs/g.md", "just text\n").artifacts();
        List<Link> links = ContainsLinker.extract(artifacts);
        assertThat(links).hasSize(1);
        assertThat(links.get(0).targetId()).isEqualTo("doc.section:docs/g.md#_root");
    }
}
